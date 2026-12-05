package com.iflytek.skillhub.auth.federation.association;

/** Published inside the OIDC association transaction before it activates an unbound directory membership. */
public record DirectoryMembershipBindingEvent(String organizationId, String membershipId, String userId) {}
