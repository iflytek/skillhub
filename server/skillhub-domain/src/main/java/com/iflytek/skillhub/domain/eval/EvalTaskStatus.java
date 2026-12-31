package com.iflytek.skillhub.domain.eval;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Strict lifecycle state machine for an evaluation task.
 *
 * <pre>
 * PENDING -> PREPARING -> QUEUED -> RUNNING -> SCORING -> SUCCEEDED
 *    |           |          |          |          |
 *    +-----------+----------+----------+----------+--> FAILED / TIMEOUT
 *    +-----------+----------+----------+-------------> CANCELLED
 * </pre>
 */
public enum EvalTaskStatus {
    PENDING,
    PREPARING,
    QUEUED,
    RUNNING,
    SCORING,
    SUCCEEDED,
    FAILED,
    TIMEOUT,
    CANCELLED;

    private static final Map<EvalTaskStatus, Set<EvalTaskStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<EvalTaskStatus, Set<EvalTaskStatus>> map = new EnumMap<>(EvalTaskStatus.class);
        map.put(PENDING, EnumSet.of(PREPARING, FAILED, TIMEOUT, CANCELLED));
        map.put(PREPARING, EnumSet.of(QUEUED, FAILED, TIMEOUT, CANCELLED));
        map.put(QUEUED, EnumSet.of(RUNNING, FAILED, TIMEOUT, CANCELLED));
        map.put(RUNNING, EnumSet.of(SCORING, FAILED, TIMEOUT, CANCELLED));
        map.put(SCORING, EnumSet.of(SUCCEEDED, FAILED, TIMEOUT));
        map.put(SUCCEEDED, EnumSet.noneOf(EvalTaskStatus.class));
        map.put(FAILED, EnumSet.noneOf(EvalTaskStatus.class));
        map.put(TIMEOUT, EnumSet.noneOf(EvalTaskStatus.class));
        map.put(CANCELLED, EnumSet.noneOf(EvalTaskStatus.class));
        ALLOWED_TRANSITIONS = Map.copyOf(map);
    }

    public boolean canTransitionTo(EvalTaskStatus target) {
        if (target == null) {
            return false;
        }
        return ALLOWED_TRANSITIONS.getOrDefault(this, Set.of()).contains(target);
    }

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == TIMEOUT || this == CANCELLED;
    }

    public boolean isActive() {
        return !isTerminal();
    }
}
