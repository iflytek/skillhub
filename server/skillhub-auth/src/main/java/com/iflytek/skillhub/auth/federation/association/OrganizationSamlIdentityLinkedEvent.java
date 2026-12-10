package com.iflytek.skillhub.auth.federation.association;

/** A SAML identity was associated within the current transaction. */
public record OrganizationSamlIdentityLinkedEvent(
        String actorUserId, String organizationId, String connectionId, String bindingId, boolean firstLogin
) {}
