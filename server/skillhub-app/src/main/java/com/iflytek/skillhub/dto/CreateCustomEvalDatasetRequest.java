package com.iflytek.skillhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Request body for importing and freezing a user-provided ({@code custom}) evaluation dataset.
 */
public record CreateCustomEvalDatasetRequest(
        @NotNull Long skillId,
        @NotBlank @Size(max = 128) String name,
        @NotBlank @Size(max = 4_194_304) String datasetJson
) {
}
