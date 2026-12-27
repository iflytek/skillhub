package com.iflytek.skillhub.dto;

import com.iflytek.skillhub.domain.eval.EvalCaseResult;
import com.iflytek.skillhub.domain.eval.EvalReport;
import java.time.Instant;
import java.util.List;

/**
 * Transport representation of an immutable {@link EvalReport} exposing availability flags
 * instead of internal object-storage keys.
 */
public record EvalReportResponse(
        Long id,
        Long taskId,
        List<EvalCaseResult> caseResults,
        int totalCount,
        long passedCount,
        double passRate,
        double overallScore,
        boolean hasLog,
        boolean hasTrajectory,
        Instant createdAt
) {
    public static EvalReportResponse from(EvalReport report) {
        return new EvalReportResponse(
                report.getId(),
                report.getTaskId(),
                report.getCaseResults(),
                report.totalCount(),
                report.passedCount(),
                report.passRate(),
                report.getOverallScore(),
                report.getLogUri() != null && !report.getLogUri().isBlank(),
                report.getTrajectoryUri() != null && !report.getTrajectoryUri().isBlank(),
                report.getCreatedAt()
        );
    }
}
