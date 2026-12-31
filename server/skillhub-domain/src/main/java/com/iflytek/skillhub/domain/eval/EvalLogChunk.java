package com.iflytek.skillhub.domain.eval;

import java.util.Objects;

/**
 * Bounded slice of execution log output read from an {@link EvalRunner}.
 */
public record EvalLogChunk(
        Long taskId,
        String content,
        long offset,
        long nextOffset,
        boolean eof
) {
    public EvalLogChunk {
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (offset < 0 || nextOffset < offset) {
            throw new IllegalArgumentException("Invalid log offsets: offset=" + offset + ", nextOffset=" + nextOffset);
        }
        content = content == null ? "" : content;
    }
}
