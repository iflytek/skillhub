package com.iflytek.skillhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.association.OrganizationWorkplaceIdentityLinkedEvent;
import com.iflytek.skillhub.auth.federation.association.OrganizationSamlIdentityLinkedEvent;
import com.iflytek.skillhub.auth.federation.association.OrganizationCasIdentityLinkedEvent;
import com.iflytek.skillhub.auth.federation.association.OrganizationOidcIdentityLinkedEvent;
import com.iflytek.skillhub.auth.connection.persistence.LoginConnectionRepository;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Records a successful self-link in the same transaction as the new binding. */
@Component
public class OrganizationOidcSelfLinkAuditListener {
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final ObjectMapper mapper;
    private final LoginConnectionRepository connections;

    public OrganizationOidcSelfLinkAuditListener(AuditLogService audit, RequestIdAccessor requestIds,
                                                  ObjectMapper mapper, LoginConnectionRepository connections) {
        this.audit = audit;
        this.requestIds = requestIds;
        this.mapper = mapper;
        this.connections = connections;
    }

    @EventListener
    public void record(OrganizationOidcIdentityLinkedEvent event) {
        String detail = mapper.createObjectNode().put("bindingId", event.bindingId()).toString();
        audit.recordOrganizationLoginConnection(event.actorUserId(), "OIDC_IDENTITY_LINKED",
                event.organizationId(), event.connectionId(), requestIds.current(), true, detail);
    }

    @EventListener
    public void record(OrganizationCasIdentityLinkedEvent event) {
        String detail = mapper.createObjectNode().put("bindingId", event.bindingId()).toString();
        audit.recordOrganizationLoginConnection(event.actorUserId(),
                event.firstLogin() ? "CAS_FIRST_LOGIN_BOUND" : "CAS_IDENTITY_LINKED",
                event.organizationId(), event.connectionId(), requestIds.current(), true, detail);
    }

    @EventListener
    public void record(OrganizationWorkplaceIdentityLinkedEvent event) {
        var connection = connections.findByOrganizationIdAndId(event.organizationId(), event.connectionId()).orElseThrow();
        var detail = mapper.createObjectNode().put("bindingId", event.bindingId())
                .put("revisionId", connection.getActiveRevisionId());
        String action = event.type().value().toUpperCase(java.util.Locale.ROOT)
                + (event.firstLogin() ? "_FIRST_LOGIN_BOUND" : "_IDENTITY_LINKED");
        audit.recordOrganizationLoginConnection(event.actorUserId(), action, event.organizationId(), event.connectionId(),
                requestIds.current(), true, detail.toString());
    }

    @EventListener
    public void record(OrganizationSamlIdentityLinkedEvent event) {
        String revisionId = connections.findByOrganizationIdAndId(event.organizationId(), event.connectionId())
                .map(connection -> connection.getActiveRevisionId()).orElse(null);
        var detailNode = mapper.createObjectNode().put("bindingId", event.bindingId());
        if (revisionId != null) {
            detailNode.put("revisionId", revisionId);
        }
        audit.recordOrganizationLoginConnection(event.actorUserId(),
                event.firstLogin() ? "SAML_FIRST_LOGIN_BOUND" : "SAML_IDENTITY_LINKED",
                event.organizationId(), event.connectionId(), requestIds.current(), true, detailNode.toString());
    }
}
