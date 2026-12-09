package com.iflytek.skillhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.skillhub.auth.federation.association.OrganizationSamlIdentityLinkedEvent;
import com.iflytek.skillhub.auth.federation.association.OrganizationCasIdentityLinkedEvent;
import com.iflytek.skillhub.auth.federation.association.OrganizationOidcIdentityLinkedEvent;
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

    public OrganizationOidcSelfLinkAuditListener(AuditLogService audit, RequestIdAccessor requestIds,
                                                  ObjectMapper mapper) {
        this.audit = audit;
        this.requestIds = requestIds;
        this.mapper = mapper;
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
    public void record(OrganizationSamlIdentityLinkedEvent event) {
        String detail = mapper.createObjectNode().put("bindingId", event.bindingId()).toString();
        audit.recordOrganizationLoginConnection(event.actorUserId(),
                event.firstLogin() ? "SAML_FIRST_LOGIN_BOUND" : "SAML_IDENTITY_LINKED",
                event.organizationId(), event.connectionId(), requestIds.current(), true, detail);
    }
}
