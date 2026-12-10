package com.iflytek.skillhub.domain.event;

/** Transactional account and binding facts, without upstream claims or credentials. */
public sealed interface NamespaceEnrollmentIdentityEvent {
    String userId();

    record Activated(String userId) implements NamespaceEnrollmentIdentityEvent {}

    record Approved(String userId, boolean wasPending) implements NamespaceEnrollmentIdentityEvent {}

    record Pending(String userId) implements NamespaceEnrollmentIdentityEvent {}

    record PublicRegistration(String userId, String providerCode, Long bindingId, boolean activated)
            implements NamespaceEnrollmentIdentityEvent {}

    record EnterpriseBinding(String userId, String organizationId, String membershipId, String bindingId,
                             boolean activated) implements NamespaceEnrollmentIdentityEvent {}
}
