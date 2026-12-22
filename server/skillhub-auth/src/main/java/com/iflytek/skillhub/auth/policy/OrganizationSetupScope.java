package com.iflytek.skillhub.auth.policy;

import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_DOMAINS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.MANAGE_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_DIRECTORY_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.ROTATE_LOGIN_SECRETS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DIRECTORY_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_DOMAINS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_LOGIN_CONNECTIONS;
import static com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction.VIEW_ORGANIZATION;

import com.iflytek.skillhub.domain.organization.OrganizationAdministrativeAction;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Scopes grantable to a temporary enterprise IT setup link. */
public enum OrganizationSetupScope {
    DOMAINS(EnumSet.of(VIEW_DOMAINS, MANAGE_DOMAINS)),
    LOGIN(EnumSet.of(VIEW_LOGIN_CONNECTIONS, MANAGE_LOGIN_CONNECTIONS)),
    LOGIN_SECRETS(EnumSet.of(VIEW_LOGIN_CONNECTIONS, ROTATE_LOGIN_SECRETS)),
    DIRECTORY(EnumSet.of(VIEW_DIRECTORY_CONNECTIONS, MANAGE_DIRECTORY_CONNECTIONS)),
    DIRECTORY_SECRETS(EnumSet.of(VIEW_DIRECTORY_CONNECTIONS, ROTATE_DIRECTORY_SECRETS));

    private final Set<OrganizationAdministrativeAction> actions;

    OrganizationSetupScope(Set<OrganizationAdministrativeAction> actions) {
        this.actions = Set.copyOf(actions);
    }

    public Set<OrganizationAdministrativeAction> actions() {
        return actions;
    }

    public static Optional<OrganizationSetupScope> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    public static Set<OrganizationAdministrativeAction> actionsFor(Set<OrganizationSetupScope> scopes) {
        EnumSet<OrganizationAdministrativeAction> actions = EnumSet.of(VIEW_ORGANIZATION);
        scopes.forEach(scope -> actions.addAll(scope.actions));
        return actions;
    }
}
