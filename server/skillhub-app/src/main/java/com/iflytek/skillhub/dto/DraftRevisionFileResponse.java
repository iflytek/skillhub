package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.authoring.DraftRevisionFile;

/** File metadata inside a historical draft revision snapshot. */
public record DraftRevisionFileResponse(
        String path,
        String sha256,
        Long size,
        String contentType
) {

    public static DraftRevisionFileResponse from(DraftRevisionFile file) {
        return new DraftRevisionFileResponse(
                file.getFilePath(),
                file.getSha256(),
                file.getSize(),
                file.getContentType());
    }
}
