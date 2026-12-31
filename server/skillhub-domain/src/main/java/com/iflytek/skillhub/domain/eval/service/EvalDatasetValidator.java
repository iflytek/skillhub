package com.iflytek.skillhub.domain.eval.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalCaseSpec;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleType;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.springframework.stereotype.Component;

/**
 * Validates and normalizes Dataset Schema v1 payloads before persistence or snapshot freezing.
 * Both {@code custom} uploads and {@code auto} model outputs pass through this gate.
 */
@Component
public class EvalDatasetValidator {

    public static final String SCHEMA_V1 = "v1";
    public static final int MAX_CASES = 100;
    public static final int MAX_CASE_ID_LENGTH = 128;
    public static final int MAX_INPUT_LENGTH = 64_000;
    public static final int MAX_EXPECTED_LENGTH = 32_000;
    public static final int MAX_FIELD_LENGTH = 256;
    public static final int MAX_REGEX_LENGTH = 512;
    public static final double MAX_WEIGHT = 1_000.0;
    public static final int DEFAULT_MAX_DATASET_BYTES = 4 * 1024 * 1024;

    private static final Pattern CODE_FENCE_PATTERN =
            Pattern.compile("(?s)^\\s*```(?:json)?\\s*(.+?)\\s*```\\s*$");

    private final ObjectMapper strictMapper;

    public EvalDatasetValidator(ObjectMapper objectMapper) {
        this.strictMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
    }

    public EvalDatasetSpec parseAndValidate(String rawJson) {
        return parseAndValidate(rawJson, DEFAULT_MAX_DATASET_BYTES);
    }

    /**
     * Enforces the UTF-8 byte cap before JSON parsing, strips surrounding Markdown code fences
     * emitted by LLMs, validates Schema v1 structure and scoring rules, and returns a normalized spec.
     */
    public EvalDatasetSpec parseAndValidate(String rawJson, int maxBytes) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new DomainBadRequestException("error.eval.dataset.payloadEmpty");
        }
        int effectiveMaxBytes = maxBytes > 0 ? maxBytes : DEFAULT_MAX_DATASET_BYTES;
        if (rawJson.getBytes(StandardCharsets.UTF_8).length > effectiveMaxBytes) {
            throw new DomainBadRequestException("error.eval.dataset.payloadTooLarge", effectiveMaxBytes);
        }
        String unwrapped = stripCodeFence(rawJson.trim());
        EvalDatasetSpec parsed;
        try {
            parsed = strictMapper.readValue(unwrapped, EvalDatasetSpec.class);
        } catch (JsonProcessingException exception) {
            throw new DomainBadRequestException("error.eval.dataset.invalidJson");
        }
        return validate(parsed);
    }

    public EvalDatasetSpec validate(EvalDatasetSpec spec) {
        if (spec == null) {
            throw new DomainBadRequestException("error.eval.dataset.payloadEmpty");
        }
        if (spec.schemaVersion() == null || !SCHEMA_V1.equals(spec.schemaVersion().trim())) {
            throw new DomainBadRequestException("error.eval.dataset.unsupportedSchema",
                    spec.schemaVersion());
        }
        if (spec.cases() == null || spec.cases().isEmpty()) {
            throw new DomainBadRequestException("error.eval.dataset.casesEmpty");
        }
        if (spec.cases().size() > MAX_CASES) {
            throw new DomainBadRequestException("error.eval.dataset.tooManyCases", MAX_CASES);
        }

        Set<String> seenCaseIds = new HashSet<>();
        List<EvalCaseSpec> normalizedCases = new ArrayList<>(spec.cases().size());
        for (int index = 0; index < spec.cases().size(); index++) {
            EvalCaseSpec item = spec.cases().get(index);
            if (item == null) {
                throw new DomainBadRequestException("error.eval.dataset.caseInvalid", index);
            }
            normalizedCases.add(validateCase(item, index, seenCaseIds));
        }
        return new EvalDatasetSpec(SCHEMA_V1, List.copyOf(normalizedCases));
    }

    public byte[] serializeSnapshot(EvalDatasetSpec validatedSpec) {
        try {
            return strictMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(validatedSpec)
                    .getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize validated dataset spec", exception);
        }
    }

    private EvalCaseSpec validateCase(EvalCaseSpec item, int index, Set<String> seenCaseIds) {
        if (item.caseId() == null || item.caseId().isBlank()
                || item.caseId().trim().length() > MAX_CASE_ID_LENGTH) {
            throw new DomainBadRequestException("error.eval.dataset.caseIdInvalid", index);
        }
        String caseId = item.caseId().trim();
        if (!seenCaseIds.add(caseId)) {
            throw new DomainBadRequestException("error.eval.dataset.duplicateCaseId", caseId);
        }

        if (item.input() == null || item.input().isBlank()
                || item.input().length() > MAX_INPUT_LENGTH) {
            throw new DomainBadRequestException("error.eval.dataset.caseInputInvalid", caseId);
        }

        EvalRuleSpec normalizedRule = validateRule(item.rule(), caseId);
        return new EvalCaseSpec(caseId, item.input(), normalizedRule);
    }

    private EvalRuleSpec validateRule(EvalRuleSpec rule, String caseId) {
        if (rule == null || rule.type() == null) {
            throw new DomainBadRequestException("error.eval.dataset.ruleRequired", caseId);
        }
        double weight = rule.weight() == null ? 1.0 : rule.weight();
        if (Double.isNaN(weight) || Double.isInfinite(weight) || weight <= 0.0 || weight > MAX_WEIGHT) {
            throw new DomainBadRequestException("error.eval.dataset.ruleWeightInvalid", caseId);
        }

        String expected = rule.expected();
        if (expected == null || expected.isEmpty() || expected.length() > MAX_EXPECTED_LENGTH) {
            throw new DomainBadRequestException("error.eval.dataset.ruleExpectedInvalid", caseId);
        }

        String normalizedField = null;
        EvalRuleType type = rule.type();
        if (type == EvalRuleType.REGEX) {
            if (expected.length() > MAX_REGEX_LENGTH) {
                throw new DomainBadRequestException("error.eval.dataset.ruleRegexInvalid", caseId);
            }
            try {
                Pattern.compile(expected);
            } catch (PatternSyntaxException exception) {
                throw new DomainBadRequestException("error.eval.dataset.ruleRegexInvalid", caseId);
            }
        } else if (type == EvalRuleType.JSON_FIELD) {
            if (rule.field() == null || rule.field().isBlank()
                    || rule.field().trim().length() > MAX_FIELD_LENGTH) {
                throw new DomainBadRequestException("error.eval.dataset.ruleFieldRequired", caseId);
            }
            normalizedField = rule.field().trim();
        }

        return new EvalRuleSpec(type, expected, normalizedField, weight);
    }

    private static String stripCodeFence(String text) {
        Matcher matcher = CODE_FENCE_PATTERN.matcher(text);
        return matcher.matches() ? matcher.group(1).trim() : text;
    }
}
