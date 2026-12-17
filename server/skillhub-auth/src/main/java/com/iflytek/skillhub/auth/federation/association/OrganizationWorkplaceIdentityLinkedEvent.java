package com.iflytek.skillhub.auth.federation.association;

import com.iflytek.skillhub.auth.federation.core.SubjectType;

/** Synchronously recorded with the binding and the exact login revision. */
public record OrganizationWorkplaceIdentityLinkedEvent(String actorUserId, String organizationId,
        String connectionId, String bindingId, SubjectType type, boolean firstLogin) {}
