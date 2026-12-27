package com.iflytek.skillhub.dto;

import java.util.Map;

/**
 * Agent execution trajectory payload associated with a completed evaluation task.
 */
public record EvalTrajectoryResponse(
        Long taskId,
        Map<String, Object> trajectory
) {
}
