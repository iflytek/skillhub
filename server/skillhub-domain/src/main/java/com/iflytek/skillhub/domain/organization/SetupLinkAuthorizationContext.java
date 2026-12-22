package com.iflytek.skillhub.domain.organization;

import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/** Scoped authorization context used only by redeemed enterprise setup links. */
public final class SetupLinkAuthorizationContext {
    private static final ThreadLocal<Grant> CURRENT = new ThreadLocal<>();

    private SetupLinkAuthorizationContext() {
    }

    public record Grant(String organizationId, Set<OrganizationAdministrativeAction> actions) {
        public Grant {
            Objects.requireNonNull(organizationId);
            actions = Set.copyOf(actions);
        }

        public boolean allows(OrganizationAdministrativeAction action) {
            return actions.contains(action);
        }
    }

    public static Grant current() {
        return CURRENT.get();
    }

    public static <T> T run(Grant grant, Supplier<T> action) {
        Grant previous = CURRENT.get();
        CURRENT.set(grant);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    public static void run(Grant grant, Runnable action) {
        run(grant, () -> {
            action.run();
            return null;
        });
    }
}
