-- psql -XAtq -v ON_ERROR_STOP=1 -v raw_generation='...' -f scripts/export-discovery-calibration.sql
-- Run on a ready, uncalibrated generation. An incomplete snapshot produces no output.
WITH documents AS (
    SELECT s.id, latest.id AS version_id,
           concat_ws(E'\n', s.display_name, s.slug, s.summary,
               CASE WHEN right(:'raw_generation', length('|task-examples-v1')) = '|task-examples-v1'
                    THEN skillhub_discovery_task_examples(latest.parsed_metadata_json) END,
               d.keywords) AS input
    FROM skill s JOIN namespace n ON n.id = s.namespace_id
    JOIN skill_search_document d ON d.skill_id = s.id AND d.namespace_id = n.id
    JOIN skill_version latest ON latest.id = s.latest_version_id AND latest.skill_id = s.id
    WHERE s.visibility = 'PUBLIC' AND n.status <> 'ARCHIVED' AND s.status = 'ACTIVE'
      AND d.status = 'ACTIVE' AND NOT s.hidden AND latest.status = 'PUBLISHED'
      AND latest.download_ready AND latest.yanked_at IS NULL
), snapshot AS (
    SELECT docs.input COLLATE "C" ~ U&'[\3400-\9fff]' AS han, e.embedding
    FROM documents docs LEFT JOIN skill_discovery_embedding e
      ON e.skill_id = docs.id AND e.version_id = docs.version_id AND e.generation = :'raw_generation'
      AND e.input_hash = encode(sha256(convert_to(docs.input, 'UTF8')), 'hex')
), means AS (
    SELECT han, count(*) AS documents, count(embedding) AS indexed,
           avg(embedding)::text::json AS mean FROM snapshot GROUP BY han
)
SELECT json_build_object('method', 'public-han-mean-v1', 'rawGeneration', :'raw_generation',
                         'han', h.mean, 'other', o.mean, 'hanDocuments', h.documents, 'otherDocuments', o.documents)
FROM means h CROSS JOIN means o
WHERE h.han AND NOT o.han AND h.indexed = h.documents AND o.indexed = o.documents;
