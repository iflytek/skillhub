package com.iflytek.skillhub.domain.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalReportAndRunnerTypesTest {

    private static final Instant T0 = Instant.parse("2026-12-27T09:10:00Z");

    @Test
    void evalReportCopiesCaseResultsImmutablyAndComputesPassMetrics() {
        List<EvalCaseResult> mutable = new ArrayList<>();
        mutable.add(new EvalCaseResult("case-1", "hi", "hello", "hello", true, 1.0, "exact match"));
        mutable.add(new EvalCaseResult("case-2", "2+2", "4", "5", false, 0.0, "mismatch"));

        EvalReport report = EvalReport.create(
                42L,
                mutable,
                0.5,
                "eval/tasks/42/run.log",
                "eval/tasks/42/trajectory.json",
                T0
        );

        mutable.clear();
        assertThat(report.totalCount()).isEqualTo(2);
        assertThat(report.passedCount()).isEqualTo(1);
        assertThat(report.passRate()).isEqualTo(0.5);
        assertThat(report.getOverallScore()).isEqualTo(0.5);
        assertThatThrownBy(() -> report.getCaseResults().add(
                new EvalCaseResult("case-3", "", "", "", true, 1.0, "")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void invalidScoresAndRunnerValueBoundsAreRejected() {
        assertThatThrownBy(() -> new EvalCaseResult("case-1", "", "", "", true, 1.5, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalCaseResult("case-1", "", "", "", false, Double.NaN, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EvalReport.create(1L, List.of(), -0.1, null, null, T0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalLogChunk(1L, "abc", 10L, 5L, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalRunnerHandle(1L, " ", "python-agent", T0))
                .isInstanceOf(IllegalArgumentException.class);

        EvalLogChunk chunk = new EvalLogChunk(1L, "line1\n", 0L, 6L, true);
        assertThat(chunk.eof()).isTrue();
        assertThat(chunk.nextOffset()).isEqualTo(6L);
    }
}
