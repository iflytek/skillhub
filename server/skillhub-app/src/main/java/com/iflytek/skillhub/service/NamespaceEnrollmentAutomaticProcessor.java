package com.iflytek.skillhub.service;

import com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.GrantRequest;
import com.iflytek.skillhub.service.NamespaceEnrollmentGrantService.Origin;
import jakarta.annotation.PreDestroy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits each automatic target independently. The durable queue also covers process interruption. */
@Component
public class NamespaceEnrollmentAutomaticProcessor {
    private static final Logger log = LoggerFactory.getLogger(NamespaceEnrollmentAutomaticProcessor.class);
    private static final int FAST_PATH_MILLIS = 350;
    private static final int RECOVERY_BATCH_SIZE = 32;
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcTemplate jdbc;
    private final NamespaceEnrollmentGate gate;
    private final NamespaceEnrollmentGrantService grants;
    private final TransactionTemplate transactions;
    private final ThreadPoolExecutor fastPath;

    public NamespaceEnrollmentAutomaticProcessor(JdbcTemplate jdbc, NamespaceEnrollmentGate gate,
                                                  NamespaceEnrollmentGrantService grants,
                                                  PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.gate = gate;
        this.grants = grants;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        // Hibernate truncates the remaining transaction time to whole seconds.
        transactions.setTimeout(2);
        var threadIds = new AtomicInteger();
        fastPath = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
            var thread = new Thread(task, "namespace-enrollment-" + threadIds.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        fastPath.allowCoreThreadTimeOut(true);
    }

    @TransactionalEventListener
    public void afterCommit(NamespaceEnrollmentFactCapture.WorkReady event) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FAST_PATH_MILLIS);
        try {
            var attempt = fastPath.submit(() -> process(event.workIds(), deadline));
            attempt.get(FAST_PATH_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | RejectedExecutionException ignored) {
            // Committed queue items remain available to the scheduled worker.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException failure) {
            log.warn("Namespace enrollment fast path deferred: {}", failure.getCause().getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${skillhub.namespace.enrollment.recovery-interval-ms:5000}")
    public void recover() {
        if (gate.enabledSince().isEmpty()) {
            return;
        }
        List<Long> due = jdbc.queryForList("""
                SELECT id FROM namespace_enrollment_work
                WHERE state = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP
                ORDER BY next_attempt_at, id LIMIT ?
                """, Long.class, RECOVERY_BATCH_SIZE);
        process(due, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean retryFailed(long policyId, long workId) {
        var interval = gate.lockEnabledSince();
        if (interval.isEmpty()) {
            return false;
        }
        return jdbc.update("""
                UPDATE namespace_enrollment_work w
                SET state = 'PENDING', attempt_count = 0, next_attempt_at = clock_timestamp(),
                    failure_code = NULL, result_at = NULL
                FROM namespace_enrollment_fact f, namespace_enrollment_policy p
                WHERE w.id = ? AND w.policy_id = ? AND w.state = 'FAILED' AND w.fact_id = f.id
                    AND p.id = w.policy_id AND p.status = 'ENABLED' AND p.revision = w.revision
                    AND p.enabled_at <= f.occurred_at AND f.occurred_at >= ? AND f.automatic_eligible
                """, workId, policyId, interval.orElseThrow().atOffset(ZoneOffset.UTC)) == 1;
    }

    private void process(List<Long> ids, long deadline) {
        for (long id : ids) {
            if (System.nanoTime() >= deadline) {
                break;
            }
            processOne(id, deadline);
        }
    }

    private void processOne(long id, long deadline) {
        Work[] attempted = new Work[1];
        try {
            transactions.executeWithoutResult(status -> {
                if (System.nanoTime() >= deadline) {
                    return;
                }
                limitDatabaseWait();
                var interval = gate.lockEnabledSince();
                if (interval.isEmpty()) {
                    return;
                }
                var work = jdbc.query("""
                        SELECT w.id, w.policy_id, w.revision, w.namespace_id, w.attempt_count,
                               f.id AS fact_id, f.user_id, f.organization_member_id, f.external_identity_id,
                               f.public_binding_id, f.source_key, f.occurred_at, f.automatic_eligible
                        FROM namespace_enrollment_work w
                        JOIN namespace_enrollment_fact f ON f.id = w.fact_id
                        WHERE w.id = ? AND w.state = 'PENDING' AND w.next_attempt_at <= CURRENT_TIMESTAMP
                        FOR UPDATE OF w SKIP LOCKED
                        """, NamespaceEnrollmentAutomaticProcessor::readWork, id).stream().findFirst();
                if (work.isEmpty()) {
                    return;
                }
                Work target = work.orElseThrow();
                attempted[0] = target;
                String result = target.automaticEligible() && !target.occurredAt().toInstant().isBefore(interval.orElseThrow())
                        ? grants.apply(target.request()).name() : "STALE_POLICY";
                jdbc.update("""
                        UPDATE namespace_enrollment_work
                        SET state = ?, attempt_count = attempt_count + 1, failure_code = NULL, result_at = clock_timestamp()
                        WHERE id = ?
                        """, result, id);
            });
        } catch (RuntimeException failure) {
            if (attempted[0] != null) {
                recordFailure(attempted[0], failure.getClass().getSimpleName());
            }
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(failure);
            String sqlState = cause instanceof SQLException sql ? sql.getSQLState() : null;
            log.warn("Namespace enrollment work deferred: workId={}, errorType={}, causeType={}, sqlState={}",
                    id, failure.getClass().getSimpleName(), cause.getClass().getSimpleName(), sqlState);
        }
    }

    private void recordFailure(Work work, String failureCode) {
        try {
            transactions.executeWithoutResult(status -> {
                limitDatabaseWait();
                int attempts = work.attemptCount() + 1;
                boolean exhausted = attempts >= MAX_ATTEMPTS;
                jdbc.update("""
                        UPDATE namespace_enrollment_work
                        SET state = ?, attempt_count = ?, failure_code = ?,
                            next_attempt_at = clock_timestamp() + make_interval(secs => ?),
                            result_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END
                        WHERE id = ? AND state = 'PENDING' AND attempt_count = ?
                        """, exhausted ? "FAILED" : "PENDING", attempts, failureCode,
                        (double) (5 << (attempts - 1)), exhausted, work.id(), work.attemptCount());
            });
        } catch (RuntimeException failure) {
            log.warn("Namespace enrollment retry state deferred: workId={}, errorType={}",
                    work.id(), failure.getClass().getSimpleName());
        }
    }

    private void limitDatabaseWait() {
        jdbc.execute("SET LOCAL lock_timeout = '100ms'");
        jdbc.execute("SET LOCAL statement_timeout = '250ms'");
    }

    private static Work readWork(ResultSet rs, int row) throws SQLException {
        var request = new GrantRequest(rs.getLong("policy_id"), rs.getLong("revision"), rs.getLong("namespace_id"),
                rs.getString("user_id"), rs.getString("organization_member_id"), rs.getString("external_identity_id"),
                NamespaceEnrollmentEligibility.nullableLong(rs, "public_binding_id"), rs.getString("source_key"),
                Origin.AUTOMATIC, null, null, rs.getLong("fact_id"), false, null);
        return new Work(rs.getLong("id"), rs.getInt("attempt_count"), rs.getObject("occurred_at", OffsetDateTime.class),
                rs.getBoolean("automatic_eligible"), request);
    }

    @PreDestroy
    void stop() {
        fastPath.shutdown();
    }

    private record Work(long id, int attemptCount, OffsetDateTime occurredAt, boolean automaticEligible,
                        GrantRequest request) { }
}
