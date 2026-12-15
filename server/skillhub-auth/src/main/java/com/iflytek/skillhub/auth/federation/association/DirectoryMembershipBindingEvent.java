package com.iflytek.skillhub.auth.federation.association;

/** Published before an approved first login activates an unbound directory membership. */
public record DirectoryMembershipBindingEvent(String organizationId, String membershipId, String userId) {}
