package com.iflytek.skillhub.domain.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Immutable evaluation report bound 1:1 to a completed {@link EvalTask}.
 */
@Entity
@Table(name = "eval_report")
public class EvalReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "case_results", nullable = false, columnDefinition = "jsonb")
    private List<EvalCaseResult> caseResults;

    @Column(name = "overall_score", nullable = false)
    private double overallScore;

    @Column(name = "log_uri", length = 768)
    private String logUri;

    @Column(name = "trajectory_uri", length = 768)
    private String trajectoryUri;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected EvalReport() {
    }

    private EvalReport(Long taskId,
                       List<EvalCaseResult> caseResults,
                       double overallScore,
                       String logUri,
                       String trajectoryUri,
                       Instant createdAt) {
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(caseResults, "caseResults must not be null");
        this.caseResults = List.copyOf(caseResults);
        if (Double.isNaN(overallScore) || Double.isInfinite(overallScore)
                || overallScore < 0.0 || overallScore > 1.0) {
            throw new IllegalArgumentException("overallScore must be within [0.0, 1.0]");
        }
        this.overallScore = overallScore;
        this.logUri = logUri;
        this.trajectoryUri = trajectoryUri;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public static EvalReport create(Long taskId,
                                    List<EvalCaseResult> caseResults,
                                    double overallScore,
                                    String logUri,
                                    String trajectoryUri,
                                    Instant now) {
        return new EvalReport(taskId, caseResults, overallScore, logUri, trajectoryUri, now);
    }

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now(Clock.systemUTC());
        }
    }

    public int totalCount() {
        return caseResults == null ? 0 : caseResults.size();
    }

    public long passedCount() {
        return caseResults == null ? 0L : caseResults.stream().filter(EvalCaseResult::passed).count();
    }

    public double passRate() {
        if (caseResults == null || caseResults.isEmpty()) {
            return 0.0;
        }
        return (double) passedCount() / caseResults.size();
    }

    public Long getId() {
        return id;
    }

    public Long getTaskId() {
        return taskId;
    }

    public List<EvalCaseResult> getCaseResults() {
        return caseResults == null ? List.of() : List.copyOf(caseResults);
    }

    public double getOverallScore() {
        return overallScore;
    }

    public String getLogUri() {
        return logUri;
    }

    public String getTrajectoryUri() {
        return trajectoryUri;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
