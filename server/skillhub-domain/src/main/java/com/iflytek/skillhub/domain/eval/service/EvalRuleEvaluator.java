package com.iflytek.skillhub.domain.eval.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalCaseResult;
import com.iflytek.skillhub.domain.eval.EvalCaseSpec;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.stereotype.Component;

/**
 * Deterministic rule-based evaluator scoring per-case Agent outputs against Dataset Schema v1
 * rules and truncating persisted JSONB preview fields so large long-context inputs/outputs
 * never bloat {@code eval_report.case_results}.
 */
@Component
public class EvalRuleEvaluator {

    public static final int MAX_REPORT_PREVIEW_CHARS = 2_000;

    public record EvaluationSummary(List<EvalCaseResult> caseResults, double overallScore) {
    }

    private final ObjectMapper objectMapper;

    public EvalRuleEvaluator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public EvaluationSummary evaluateAll(EvalDatasetSpec datasetSpec, Map<String, String> actualOutputsByCaseId) {
        Objects.requireNonNull(datasetSpec, "datasetSpec must not be null");
        Map<String, String> outputs = actualOutputsByCaseId == null ? Map.of() : actualOutputsByCaseId;

        List<EvalCaseResult> results = new ArrayList<>(datasetSpec.cases().size());
        double totalWeight = 0.0;
        double earnedWeight = 0.0;

        for (EvalCaseSpec caseSpec : datasetSpec.cases()) {
            String actual = outputs.getOrDefault(caseSpec.caseId(), "");
            EvalCaseResult result = evaluateCase(caseSpec, actual);
            results.add(result);

            double weight = caseSpec.rule().effectiveWeight();
            totalWeight += weight;
            earnedWeight += result.score() * weight;
        }

        double overallScore = totalWeight <= 0.0 ? 0.0 : clampScore(earnedWeight / totalWeight);
        return new EvaluationSummary(List.copyOf(results), overallScore);
    }

    public EvalCaseResult evaluateCase(EvalCaseSpec caseSpec, String rawActual) {
        String actual = rawActual == null ? "" : rawActual;
        EvalRuleSpec rule = caseSpec.rule();
        String expected = rule.expected() == null ? "" : rule.expected();

        boolean passed;
        String reason;

        switch (rule.type()) {
            case EXACT -> {
                passed = actual.trim().equals(expected.trim());
                reason = passed ? "Exact match succeeded" : "Output did not match expected text exactly";
            }
            case CONTAINS -> {
                passed = actual.contains(expected);
                reason = passed ? "Substring match succeeded" : "Output did not contain expected substring";
            }
            case REGEX -> {
                try {
                    passed = Pattern.compile(expected, Pattern.DOTALL).matcher(actual).find();
                    reason = passed ? "Regex pattern matched" : "Output did not match regex pattern";
                } catch (PatternSyntaxException exception) {
                    passed = false;
                    reason = "Invalid regex pattern";
                }
            }
            case JSON_FIELD -> {
                JsonMatchOutcome outcome = matchJsonField(actual, rule.field(), expected);
                passed = outcome.passed();
                reason = outcome.reason();
            }
            default -> {
                passed = false;
                reason = "Unsupported rule type: " + rule.type();
            }
        }

        return new EvalCaseResult(
                caseSpec.caseId(),
                truncatePreview(caseSpec.input()),
                truncatePreview(expected),
                truncatePreview(actual),
                passed,
                passed ? 1.0 : 0.0,
                truncatePreview(reason)
        );
    }

    private JsonMatchOutcome matchJsonField(String actual, String fieldPath, String expected) {
        if (fieldPath == null || fieldPath.isBlank()) {
            return new JsonMatchOutcome(false, "JSON field path is empty");
        }
        JsonNode current;
        try {
            current = objectMapper.readTree(extractJsonCandidate(actual));
        } catch (Exception exception) {
            return new JsonMatchOutcome(false, "Actual output is not valid JSON");
        }
        for (String segment : fieldPath.trim().split("\\.")) {
            if (current == null || current.isMissingNode() || current.isNull()) {
                return new JsonMatchOutcome(false, "Missing JSON field: " + fieldPath);
            }
            current = current.path(segment);
        }
        if (current.isMissingNode() || current.isNull()) {
            return new JsonMatchOutcome(false, "Missing JSON field: " + fieldPath);
        }
        String actualValue = current.isValueNode() ? current.asText() : current.toString();
        boolean matched = actualValue.equals(expected);
        return new JsonMatchOutcome(
                matched,
                matched ? "JSON field '" + fieldPath + "' matched"
                        : "JSON field '" + fieldPath + "' value mismatch"
        );
    }

    private static String extractJsonCandidate(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return trimmed;
    }

    public static String truncatePreview(String value) {
        if (value == null) {
            return "";
        }
        if (value.length() <= MAX_REPORT_PREVIEW_CHARS) {
            return value;
        }
        return value.substring(0, MAX_REPORT_PREVIEW_CHARS - 3) + "...";
    }

    private static double clampScore(double score) {
        if (Double.isNaN(score) || score < 0.0) {
            return 0.0;
        }
        if (score > 1.0) {
            return 1.0;
        }
        return score;
    }

    private record JsonMatchOutcome(boolean passed, String reason) {
    }
}
