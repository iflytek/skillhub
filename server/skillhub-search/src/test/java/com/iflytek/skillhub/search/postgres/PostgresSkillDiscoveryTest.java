package com.iflytek.skillhub.search.postgres;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.search.SearchQuery;
import com.iflytek.skillhub.search.SearchVisibilityScope;
import com.iflytek.skillhub.search.SkillSearchSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class PostgresSkillDiscoveryTest {
    @Test
    void skipsChangedVersionAndPreservesRecallOrderAcrossNamespaces() {
        var em = mock(EntityManager.class);
        var recall = mock(Query.class);
        var projection = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(recall, projection);
        when(recall.getResultList()).thenReturn(List.of(new Object[]{7L, true}, new Object[]{5L, true}, new Object[]{6L, true}));
        when(projection.getResultList()).thenReturn(List.of(
                new Object[]{6L, "team", "notes", "2.0.0", "Team notes", "Team summary", false},
                new Object[]{7L, "github", "notes", "1.0.0", "Notes", "Original summary", true}));
        var query = new SearchQuery("notes", null, new SearchVisibilityScope("reader", Set.of(3L), Set.of(), false),
                "relevance", 0, 8, List.of(), true, SkillSearchSource.ALL);
        var hits = new PostgresFullTextQueryService(em).discover(query, 100, null).hits();
        verify(projection).setParameter("versions", List.of(7L, 5L, 6L));
        assertThat(hits).extracting(hit -> hit.namespace() + "/" + hit.slug() + "@" + hit.version())
                .containsExactly("github/notes@1.0.0", "team/notes@2.0.0");
        assertThat(hits).allMatch(hit -> hit.matchType().equals("exact"));
    }

    @Test
    void keepsRecallOrderAndRefillsLimitAfterEligibilityChanges() {
        var em = mock(EntityManager.class);
        var recall = mock(Query.class);
        var before = mock(Query.class);
        var after = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(recall, before, after);
        when(recall.getResultList()).thenReturn(List.of(new Object[]{1L, false}, new Object[]{2L, false},
                new Object[]{3L, false}, new Object[]{4L, false}));
        when(before.getResultList()).thenReturn(List.of(
                new Object[]{2L, "team", "notes", "1.0.0", "Notes", "Summary", false, "Extract action items."},
                new Object[]{3L, "public", "actions", "2.0.0", "Follow-ups", "Summary", false, "List owners and actions."},
                new Object[]{4L, "public", "tracker", "3.0.0", "Tracker", "Summary", false, "Record action owners."}));
        when(after.getResultList()).thenReturn(List.of(
                new Object[]{4L, "public", "tracker", "3.0.0", "Tracker", "Summary", false},
                new Object[]{3L, "public", "actions", "2.0.0", "Follow-ups", "Summary", false}));
        var selector = mock(DiscoveryTaskSelector.class);
        String task = "整理会议待办";
        when(selector.select(task, List.of(new DiscoveryTaskSelector.Candidate("Notes", "Extract action items."),
                new DiscoveryTaskSelector.Candidate("Follow-ups", "List owners and actions."),
                new DiscoveryTaskSelector.Candidate("Tracker", "Record action owners.")))).thenReturn(List.of(
                new DiscoveryTaskSelector.Selection(2, "Record action owners"),
                new DiscoveryTaskSelector.Selection(1, "List owners and actions"),
                new DiscoveryTaskSelector.Selection(0, "Extract action items")));
        var service = new PostgresFullTextQueryService(em);
        service.enableTaskSelection(selector);
        var query = new SearchQuery(task, null, new SearchVisibilityScope("reader", Set.of(3L), Set.of(), false),
                "relevance", 0, 1, List.of(), true, SkillSearchSource.ALL);

        var hits = service.discover(query, 100, null).hits();

        verify(after).setParameter("versions", List.of(2L, 3L, 4L));
        assertThat(hits).singleElement().satisfies(hit -> {
            assertThat(hit.slug()).isEqualTo("actions");
            assertThat(hit.version()).isEqualTo("2.0.0");
            assertThat(hit.evidence()).isEqualTo("List owners and actions");
        });
    }

    @Test
    void exactCoordinateSkipsBothModels() {
        var em = mock(EntityManager.class);
        var recall = mock(Query.class);
        var projection = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(recall, projection);
        when(recall.getResultList()).thenReturn(List.<Object[]>of(new Object[]{7L, true}));
        when(projection.getResultList()).thenReturn(java.util.Collections.singletonList(
                new Object[]{7L, "team", "notes", "1.0.0", "Notes", "Original summary", false}));
        var service = new PostgresFullTextQueryService(em);
        var selector = mock(DiscoveryTaskSelector.class);
        var vectorIndex = mock(DiscoveryVectorIndex.class);
        service.enableVectorDiscovery(vectorIndex, java.util.Optional.empty());
        service.enableTaskSelection(selector);
        var query = new SearchQuery("team/notes", null, new SearchVisibilityScope("reader", Set.of(3L), Set.of(), false),
                "relevance", 0, 8, List.of(), true, SkillSearchSource.ALL);

        assertThat(service.discover(query, 100, null).hits()).extracting(hit -> hit.slug()).containsExactly("notes");
        verifyNoInteractions(selector, vectorIndex);
        verify(projection).setParameter("versions", List.of(7L));
    }

    @Test
    void overlapsRecallChannelsAfterAnUnmatchedCompactTask() {
        var em = mock(EntityManager.class);
        var exact = mock(Query.class);
        var lexical = mock(Query.class);
        var semantic = mock(Query.class);
        var evidence = mock(Query.class);
        var projection = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (sql.contains("e.embedding")) return semantic;
            if (sql.contains("lower(d.title) = :task")) return lexical;
            if (sql.contains("parsed_metadata_json")) return evidence;
            return sql.contains("latest.id IN") ? projection : exact;
        });
        var lexicalStarted = new CountDownLatch(1);
        var embeddingStarted = new CountDownLatch(1);
        when(exact.getResultList()).thenReturn(List.of());
        when(lexical.getResultList()).thenAnswer(call -> {
            lexicalStarted.countDown();
            assertThat(embeddingStarted.await(2, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        String task = "提炼行动项";
        var vectorIndex = mock(DiscoveryVectorIndex.class);
        when(vectorIndex.queryVectors(task)).thenAnswer(call -> {
            embeddingStarted.countDown();
            assertThat(lexicalStarted.await(2, TimeUnit.SECONDS)).isTrue();
            return List.of("[1,0]");
        });
        when(semantic.getResultList()).thenReturn(List.<Object[]>of(new Object[]{7L, false, 11L}));
        when(evidence.getResultList()).thenReturn(List.<Object[]>of(
                new Object[]{7L, "team", "notes", "1.0.0", "Notes", "Summary", false, "Extract action items."}));
        when(projection.getResultList()).thenReturn(List.<Object[]>of(
                new Object[]{7L, "team", "notes", "1.0.0", "Notes", "Summary", false}));
        var selector = mock(DiscoveryTaskSelector.class);
        when(selector.select(task, List.of(new DiscoveryTaskSelector.Candidate("Notes", "Extract action items."))))
                .thenReturn(List.of(new DiscoveryTaskSelector.Selection(0, "Extract action items")));
        var service = new PostgresFullTextQueryService(em);
        service.enableVectorDiscovery(vectorIndex, java.util.Optional.empty());
        service.enableTaskSelection(selector);
        var query = new SearchQuery(task, null, new SearchVisibilityScope("reader", Set.of(3L), Set.of(), false),
                "relevance", 0, 8, List.of(), true, SkillSearchSource.ALL);

        assertThat(service.discover(query, 100, null).hits()).singleElement().satisfies(hit -> {
            assertThat(hit.version()).isEqualTo("1.0.0");
            assertThat(hit.matchType()).isEqualTo("semantic");
            assertThat(hit.evidence()).isEqualTo("Extract action items");
        });
    }

    @Test
    void continuesAnEmptyModelBatchAndRejectsChangedWindow() {
        var em = mock(EntityManager.class);
        var recall = mock(Query.class);
        var evidence = mock(Query.class);
        var projection = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenAnswer(call -> {
            String sql = call.getArgument(0);
            if (sql.contains("parsed_metadata_json")) return evidence;
            return sql.contains("latest.id IN") ? projection : recall;
        });
        var rows = LongStream.rangeClosed(1, 22).mapToObj(id -> new Object[]{id, false, id}).toList();
        when(recall.getResultList()).thenReturn(rows, rows, rows.subList(1, rows.size()));
        var firstBatch = LongStream.rangeClosed(1, 20).mapToObj(id -> new Object[]{id, "team", "skill-" + id,
                "1.0.0", "Skill " + id, "Summary", false, "Prepare an agenda."}).toList();
        when(evidence.getResultList()).thenReturn(firstBatch, List.of(
                new Object[]{21L, "team", "actions", "1.0.2", "Actions", "Summary", false, "Extract action items."},
                new Object[]{22L, "public", "notes", "3.0.0", "Notes", "Summary", false, "Summarize the discussion."}));
        when(projection.getResultList()).thenReturn(List.<Object[]>of(
                new Object[]{21L, "team", "actions", "1.0.2", "Actions", "Summary", false}));
        var selector = mock(DiscoveryTaskSelector.class);
        String task = "extract meeting actions";
        when(selector.select(eq(task), anyList())).thenReturn(List.of(),
                List.of(new DiscoveryTaskSelector.Selection(0, "Extract action items")));
        var service = new PostgresFullTextQueryService(em);
        service.enableTaskSelection(selector);
        var query = new SearchQuery(task, null, new SearchVisibilityScope("reader", Set.of(3L), Set.of(), false),
                "relevance", 0, 8, List.of(), true, SkillSearchSource.ALL);

        var first = service.discover(query, 100, null);
        assertThat(first.hits()).isEmpty();
        assertThat(first.nextCursor()).isNotNull();
        var second = service.discover(query, 100, first.nextCursor());
        assertThat(second.hits()).extracting(hit -> hit.slug() + "@" + hit.version()).containsExactly("actions@1.0.2");
        assertThat(second.nextCursor()).isNull();
        assertThatThrownBy(() -> service.discover(query, 100, first.nextCursor())).isInstanceOf(DomainBadRequestException.class);
        verify(evidence).setParameter("versions", LongStream.rangeClosed(1, 20).boxed().toList());
        verify(evidence).setParameter("versions", List.of(21L, 22L));
        verify(selector, times(2)).select(eq(task), anyList());
    }
}
