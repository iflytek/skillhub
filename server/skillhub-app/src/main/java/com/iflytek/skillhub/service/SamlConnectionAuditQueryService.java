package com.iflytek.skillhub.service;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_AUDIT;

import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.domain.organization.OrganizationAuthorizationService;
import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.skillhub.dto.PageResponse;
import com.iflytek.skillhub.dto.SamlConnectionAuditItemResponse;
import com.iflytek.skillhub.repository.SamlConnectionAuditQueryRepository;
import java.time.Instant;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only, tenant-scoped diagnostics for supported organization connections. */
@Service
public class SamlConnectionAuditQueryService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final String NOT_FOUND = "error.loginConnection.notFound";

    private final LoginConnectionRepository connections;
    private final OrganizationAuthorizationService authorization;
    private final SamlConnectionAuditQueryRepository audits;

    public SamlConnectionAuditQueryService(
            LoginConnectionRepository connections,
            OrganizationAuthorizationService authorization,
            SamlConnectionAuditQueryRepository audits
    ) {
        this.connections = connections;
        this.authorization = authorization;
        this.audits = audits;
    }

    @Transactional(readOnly = true)
    public PageResponse<SamlConnectionAuditItemResponse> list(
            String organizationId,
            String connectionId,
            String actorUserId,
            int page,
            int size,
            String revision,
            String category,
            String result,
            String requestId,
            Instant startTime,
            Instant endTime
    ) {
        // Resolve the tenant-owned connection first. This prevents a platform role
        // or a cross-tenant connection id from reaching the authorization/query path.
        var connection = connections.findByOrganizationIdAndId(organizationId, connectionId)
                .filter(item -> item.isSaml() || item.workplace() != null || "gateway".equals(item.getAdapterKey()))
                .orElseThrow(() -> new DomainNotFoundException(NOT_FOUND));
        authorization.requireAllowed(organizationId, actorUserId, VIEW_AUDIT);
        validatePage(page, size);
        if (startTime != null && endTime != null && startTime.isAfter(endTime)) {
            throw new DomainBadRequestException("error.pagination.invalid", MAX_PAGE_SIZE);
        }
        return audits.list(organizationId, connection.getId(), page, size,
                normalize(revision), normalizeCategory(category), normalizeResult(result), normalize(requestId),
                startTime, endTime);
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new DomainBadRequestException("error.pagination.invalid", MAX_PAGE_SIZE);
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.strip();
        return normalized.isEmpty() ? null : normalized;
    }

    private static String normalizeCategory(String value) {
        String normalized = normalize(value);
        return normalized == null ? null : normalized.toUpperCase(Locale.ROOT);
    }

    private static String normalizeResult(String value) {
        String normalized = normalize(value);
        return normalized == null ? null : normalized.toUpperCase(Locale.ROOT);
    }
}
