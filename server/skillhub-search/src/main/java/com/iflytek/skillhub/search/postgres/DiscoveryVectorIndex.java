package com.iflytek.skillhub.search.postgres;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Maintains only the selected generation. Old generations remain available for an explicit rollback. */
@Component
@ConditionalOnProperty(name = "skillhub.discovery.mode", havingValue = "vector")
public class DiscoveryVectorIndex {
    private static final Logger log = LoggerFactory.getLogger(DiscoveryVectorIndex.class);
    private static final String BASE_INPUT = "concat_ws(E'\\n', s.display_name, s.slug, s.summary, d.keywords)";
    private static final String INPUT_WITH_EXAMPLES = "concat_ws(E'\\n', s.display_name, s.slug, s.summary, "
            + "skillhub_discovery_task_examples(latest.parsed_metadata_json), d.keywords)";
    private static final String ELIGIBLE = " FROM skill_search_document d JOIN skill s ON s.id=d.skill_id "
            + "JOIN namespace n ON n.id=s.namespace_id AND n.id=d.namespace_id "
            + "JOIN skill_version latest ON s.latest_version_id=latest.id AND latest.skill_id=s.id "
            + "WHERE s.visibility IN ('PUBLIC','NAMESPACE_ONLY') AND d.status='ACTIVE' AND s.status='ACTIVE' "
            + "AND NOT s.hidden AND latest.status='PUBLISHED' AND latest.download_ready AND latest.yanked_at IS NULL ";
    private final String input;
    private final String inputHash;
    private final String missing;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final DiscoveryEmbeddingClient client;
    private volatile boolean initialized;
    private volatile boolean ready;
    final double threshold;

    public DiscoveryVectorIndex(JdbcTemplate jdbc, TransactionTemplate transaction, DiscoveryEmbeddingClient client,
            @Value("${skillhub.discovery.embedding.threshold}") double threshold) {
        if (!Double.isFinite(threshold) || threshold < -1 || threshold > 1) throw new IllegalArgumentException("Invalid discovery threshold");
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.client = client;
        this.input = client.taskExamples ? INPUT_WITH_EXAMPLES : BASE_INPUT;
        this.inputHash = "encode(sha256(convert_to(" + input + ", 'UTF8')), 'hex')";
        this.missing = ELIGIBLE + " AND NOT EXISTS (SELECT 1 FROM skill_discovery_embedding e WHERE e.skill_id=s.id "
                + "AND e.version_id=latest.id AND e.generation=? AND e.input_hash=" + inputHash + ")";
        this.threshold = threshold;
    }

    String generation() { return client.generation; }
    String inputHash() { return inputHash; }
    List<String> queryVectors(String task) {
        if (!ready) throw new DiscoveryUnavailableException();
        return client.queries(task);
    }

    private record Document(long skill, long version, String hash, String text) {}

    @Scheduled(fixedDelayString = "${skillhub.discovery.embedding.refresh-ms:5000}")
    public void refresh() {
        try {
            if (!initialized) {
                jdbc.execute("CREATE EXTENSION IF NOT EXISTS vector");
                jdbc.execute("CREATE TABLE IF NOT EXISTS skill_discovery_embedding (skill_id bigint NOT NULL REFERENCES skill(id) ON DELETE CASCADE, "
                        + "version_id bigint NOT NULL REFERENCES skill_version(id) ON DELETE CASCADE, generation text NOT NULL, input_hash text NOT NULL, "
                        + "embedding vector NOT NULL, PRIMARY KEY (generation,skill_id))");
                initialized = true;
            }
            ready = Boolean.TRUE.equals(transaction.execute(status -> refreshBatch()));
        } catch (DataAccessException | DiscoveryUnavailableException e) {
            ready = false;
            log.warn("Discovery vector index refresh unavailable");
        }
    }

    private boolean refreshBatch() {
        // Serialize indexers per generation, and hold publication/visibility rows stable during the bounded provider call.
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, 1083))", Boolean.class, generation()))) {
            return allIndexed();
        }
        // An input hash belongs to its generation. Other generations still lose ineligible or superseded versions.
        jdbc.update("DELETE FROM skill_discovery_embedding e WHERE NOT EXISTS (SELECT 1" + ELIGIBLE
                + " AND s.id=e.skill_id AND latest.id=e.version_id AND (e.generation<>? OR " + inputHash + "=e.input_hash))",
                generation());
        List<Document> batch = jdbc.query("SELECT s.id, latest.id, " + inputHash + ", " + input + missing
                + " ORDER BY s.id LIMIT 16 FOR SHARE OF s,d,latest,n", (r, i) -> new Document(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4)), generation());
        if (!batch.isEmpty()) {
            List<String> vectors = client.passages(batch.stream().map(Document::text).toList());
            for (int i = 0; i < batch.size(); i++) {
                Document doc = batch.get(i);
                jdbc.update("INSERT INTO skill_discovery_embedding(skill_id,version_id,generation,input_hash,embedding) VALUES (?,?,?,?,CAST(? AS vector)) "
                        + "ON CONFLICT(generation,skill_id) DO UPDATE SET version_id=excluded.version_id,input_hash=excluded.input_hash,embedding=excluded.embedding",
                        doc.skill(), doc.version(), generation(), doc.hash(), vectors.get(i));
            }
        }
        return allIndexed();
    }

    private boolean allIndexed() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT NOT EXISTS (SELECT 1" + missing + ")", Boolean.class, generation()));
    }
}
