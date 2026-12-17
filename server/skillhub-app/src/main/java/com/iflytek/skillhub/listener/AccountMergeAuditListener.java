package com.iflytek.skillhub.listener;

import com.iflytek.skillhub.auth.merge.AccountMergeService.MergeAttempt;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Failed writes have no surviving merge transaction. Record only the actor, step and request ids. */
@Component
public class AccountMergeAuditListener {
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;

    public AccountMergeAuditListener(AuditLogService audit, RequestIdAccessor requestIds) {
        this.audit = audit;
        this.requestIds = requestIds;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failed(MergeAttempt attempt) {
        audit.record(attempt.actor(), attempt.action() + "_FAILED", "ACCOUNT_MERGE_REQUEST", attempt.id(),
                requestIds.current(), null, null, null);
    }
}
