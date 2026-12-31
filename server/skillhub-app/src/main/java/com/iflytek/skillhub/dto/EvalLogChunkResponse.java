package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.eval.EvalLogChunk;

/**
 * Bounded log slice response for an evaluation task.
 */
public record EvalLogChunkResponse(
        Long taskId,
        String content,
        long offset,
        long nextOffset,
        boolean eof
) {
    public static EvalLogChunkResponse from(EvalLogChunk chunk) {
        return new EvalLogChunkResponse(
                chunk.taskId(),
                chunk.content(),
                chunk.offset(),
                chunk.nextOffset(),
                chunk.eof()
        );
    }
}
