package com.iflytek.skillhub.domain.eval.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.domain.eval.EvalDatasetSpec;
import com.iflytek.skillhub.domain.eval.EvalRuleType;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalDatasetValidatorTest {

    private final EvalDatasetValidator validator = new EvalDatasetValidator(new ObjectMapper());

    @Test
    void validLongContextAndMarkdownFencedJsonAreNormalizedAndSerializable() {
        String longInput = "L".repeat(60_000);
        String fenced = """
                ```json
                {
                  "schemaVersion": "v1",
                  "cases": [
                    {
                      "caseId": " c1 ",
                      "input": "%s",
                      "rule": {
                        "type": "REGEX",
                        "expected": "ValueError:\\\\s+\\\\w+"
                      }
                    },
                    {
                      "caseId": "c2",
                      "input": "Return JSON status",
                      "rule": {
                        "type": "JSON_FIELD",
                        "field": " result.status ",
                        "expected": "ok",
                        "weight": 2.5
                      }
                    }
                  ]
                }
                ```
                """.formatted(longInput);

        EvalDatasetSpec validated = validator.parseAndValidate(fenced);
        assertThat(validated.schemaVersion()).isEqualTo("v1");
        assertThat(validated.cases()).hasSize(2);
        assertThat(validated.cases().get(0).caseId()).isEqualTo("c1");
        assertThat(validated.cases().get(0).input()).hasSize(60_000);
        assertThat(validated.cases().get(0).rule().type()).isEqualTo(EvalRuleType.REGEX);
        assertThat(validated.cases().get(0).rule().weight()).isEqualTo(1.0);
        assertThat(validated.cases().get(1).rule().field()).isEqualTo("result.status");
        assertThat(validated.cases().get(1).rule().weight()).isEqualTo(2.5);

        byte[] snapshot = validator.serializeSnapshot(validated);
        EvalDatasetSpec reloaded = validator.parseAndValidate(new String(snapshot, StandardCharsets.UTF_8));
        assertThat(reloaded).isEqualTo(validated);
    }

    @Test
    void rejectsOversizedBytesBeforeJsonParsingAndInvalidSchemaRules() {
        String oversized = "{\"schemaVersion\":\"v1\",\"cases\":[" + " ".repeat(200) + "]}";
        assertThatThrownBy(() -> validator.parseAndValidate(oversized, 64))
                .isInstanceOf(DomainBadRequestException.class)
                .extracting(ex -> ((DomainBadRequestException) ex).messageCode())
                .isEqualTo("error.eval.dataset.payloadTooLarge");

        assertThatThrownBy(() -> validator.parseAndValidate(" "))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("{not-json}"))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("""
                {"schemaVersion":"v2","cases":[{"caseId":"c1","input":"x","rule":{"type":"EXACT","expected":"y"}}]}
                """))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("""
                {"schemaVersion":"v1","cases":[]}
                """))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("""
                {
                  "schemaVersion":"v1",
                  "cases":[
                    {"caseId":"dup","input":"x","rule":{"type":"EXACT","expected":"y"}},
                    {"caseId":"dup","input":"z","rule":{"type":"CONTAINS","expected":"y"}}
                  ]
                }
                """))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("""
                {"schemaVersion":"v1","cases":[{"caseId":"c1","input":"x","rule":{"type":"REGEX","expected":"[unclosed"}}]}
                """))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("""
                {"schemaVersion":"v1","cases":[{"caseId":"c1","input":"x","rule":{"type":"JSON_FIELD","expected":"ok"}}]}
                """))
                .isInstanceOf(DomainBadRequestException.class);

        assertThatThrownBy(() -> validator.parseAndValidate("""
                {"schemaVersion":"v1","cases":[{"caseId":"c1","input":"x","rule":{"type":"EXACT","expected":"ok","weight":-1}}]}
                """))
                .isInstanceOf(DomainBadRequestException.class);
    }
}
