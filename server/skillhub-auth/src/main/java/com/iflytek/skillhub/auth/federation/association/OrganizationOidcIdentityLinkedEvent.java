package com.iflytek.skillhub.auth.federation.association;

/** Signals a newly persisted OIDC binding using only internal record identifiers. */
public record OrganizationOidcIdentityLinkedEvent(
        String actorUserId,
        String organizationId,
        String connectionId,
        String bindingId
) {}
