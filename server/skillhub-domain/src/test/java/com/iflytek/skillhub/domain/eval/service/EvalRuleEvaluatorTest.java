package com.iflytek.skillhub.domain.eval.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalCaseSpec;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleType;
import com.iflytek.skillhub.domain.eval.service.EvalRuleEvaluator.EvaluationSummary;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class EvalRuleEvaluatorTest {

    private final EvalRuleEvaluator evaluator = new EvalRuleEvaluator(new ObjectMapper());

    @Test
    void evaluatesExactContainsRegexAndNestedJsonFieldWithWeightedScoreAndTruncation() {
        String hugeInput = "X".repeat(5_000);
        EvalDatasetSpec spec = new EvalDatasetSpec("v1", List.of(
                new EvalCaseSpec("c-exact", hugeInput,
                        new EvalRuleSpec(EvalRuleType.EXACT, "OK", null, 1.0)),
                new EvalCaseSpec("c-contains", "check log",
                        new EvalRuleSpec(EvalRuleType.CONTAINS, "ValueError", null, 1.0)),
                new EvalCaseSpec("c-regex", "find count",
                        new EvalRuleSpec(EvalRuleType.REGEX, "words=\\d+", null, 2.0)),
                new EvalCaseSpec("c-json", "parse json",
                        new EvalRuleSpec(EvalRuleType.JSON_FIELD, "ready", "result.status", 2.0))
        ));

        Map<String, String> outputs = Map.of(
                "c-exact", "  OK  ",
                "c-contains", "Found TypeError instead",
                "c-regex", "summary:\nwords=42",
                "c-json", "```json\n{\"result\":{\"status\":\"ready\"}}\n```"
        );

        EvaluationSummary summary = evaluator.evaluateAll(spec, outputs);
        assertThat(summary.caseResults()).hasSize(4);
        assertThat(summary.caseResults().get(0).passed()).isTrue();
        assertThat(summary.caseResults().get(0).input()).hasSize(EvalRuleEvaluator.MAX_REPORT_PREVIEW_CHARS);
        assertThat(summary.caseResults().get(1).passed()).isFalse();
        assertThat(summary.caseResults().get(2).passed()).isTrue();
        assertThat(summary.caseResults().get(3).passed()).isTrue();

        // Earned weight = 1.0 + 0.0 + 2.0 + 2.0 = 5.0 out of 6.0
        assertThat(summary.overallScore()).isCloseTo(5.0 / 6.0, within(1e-6));
    }

    @Test
    void malformedJsonOutputFailsCleanlyForJsonFieldRule() {
        EvalCaseSpec caseSpec = new EvalCaseSpec("c-bad-json", "ask json",
                new EvalRuleSpec(EvalRuleType.JSON_FIELD, "ok", "status", 1.0));
        var result = evaluator.evaluateCase(caseSpec, "not-valid-json");
        assertThat(result.passed()).isFalse();
        assertThat(result.score()).isZero();
        assertThat(result.reason()).contains("not valid JSON");
    }
}
