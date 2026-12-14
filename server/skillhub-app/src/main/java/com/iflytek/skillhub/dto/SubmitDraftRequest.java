package com.iflytek.skillhub.dto;

/** Request body for submitting a validated draft into the publish pipeline. */
public record SubmitDraftRequest(
        String visibility
) {
}
