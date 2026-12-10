package com.iflytek.skillhub.auth.federation.association;

/** A CAS identity was associated within the current transaction. */
public record OrganizationCasIdentityLinkedEvent(
        String actorUserId, String organizationId, String connectionId, String bindingId, boolean firstLogin
) {}
