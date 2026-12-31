package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Request body for generating, validating, and freezing a model-generated ({@code auto})
 * evaluation dataset for a target Skill version.
 */
public record GenerateAutoEvalDatasetRequest(
        @NotNull Long skillId,
        @NotBlank @Size(max = 128) String name,
        @Size(max = 64) String skillVersion,
        @Min(1) @Max(100) Integer caseCount
) {
}
