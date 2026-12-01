package com.iflytek.skillhub.domain.skill;

import com.iflytek.skillhub.domain.namespace.NamespaceMemberRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.namespace.NamespaceType;
import com.iflytek.skillhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.skillhub.domain.shared.exception.DomainNotFoundException;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Ties what a TEAM skill's responsible user may do to current namespace membership. A user-owned Skill's
 * owner, and a namespace-owned Skill's maintainer, can neither read the skill's internal content nor maintain
 * it after leaving the namespace; public content stays readable as for anyone.
 */
@Component
public class SkillOwnerAccessPolicy implements SkillOwnerAccess {
    private final NamespaceRepository namespaces;
    private final NamespaceMemberRepository members;

    public SkillOwnerAccessPolicy(NamespaceRepository namespaces, NamespaceMemberRepository members) {
        this.namespaces = namespaces;
        this.members = members;
    }

    @Override
    public boolean ownerRetainsAccess(Skill skill) {
        if (skill.isNamespaceOwned()) {
            return maintainerRetainsAccess(skill);
        }
        return !ownerLeftTeamNamespace(skill);
    }

    /**
     * True when the actor is the responsible user of the Skill while still a member of its TEAM
     * namespace (REQ-OM-04): the owner of a user-owned Skill, or the single maintainer of a
     * namespace-owned one. GLOBAL and CATALOG namespaces keep their existing behaviour.
     */
    @Override
    public boolean isResponsible(Skill skill, String actor) {
        if (actor == null) {
            return false;
        }
        if (skill.isNamespaceOwned()) {
            return actor.equals(skill.getMaintainerId()) && memberOf(skill);
        }
        return actor.equals(skill.getOwnerId()) && !ownerLeftTeamNamespace(skill);
    }

    /** True when the actor is the responsible user or holds a platform role that acts as admin. */
    public boolean isResponsible(Skill skill, String actor, Set<String> platformRoles) {
        return isResponsible(skill, actor)
                || platformRoles != null && platformRoles.contains("SUPER_ADMIN");
    }

    /** True when the actor owns the skill but has left its TEAM namespace, unless SUPER_ADMIN acts. */
    public boolean isReadOnly(Skill skill, String actor, Set<String> platformRoles) {
        if (actor == null || !actor.equals(skill.getOwnerId())
                || platformRoles != null && platformRoles.contains("SUPER_ADMIN")) {
            return false;
        }
        return ownerLeftTeamNamespace(skill);
    }

    public void assertCanWrite(Skill skill, String actor, Set<String> platformRoles) {
        if (isReadOnly(skill, actor, platformRoles)) {
            throw new DomainForbiddenException("error.skill.owner.readOnly");
        }
        if (skill.isNamespaceOwned() && !isResponsible(skill, actor, platformRoles)) {
            throw new DomainForbiddenException("error.skill.access.denied", skill.getSlug());
        }
    }

    private boolean ownerLeftTeamNamespace(Skill skill) {
        var namespace = namespaces.findById(skill.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", skill.getNamespaceId()));
        return namespace.getType() == NamespaceType.TEAM && !memberOf(skill);
    }

    private boolean maintainerRetainsAccess(Skill skill) {
        String maintainerId = skill.getMaintainerId();
        if (maintainerId == null) {
            return false;
        }
        var namespace = namespaces.findById(skill.getNamespaceId())
                .orElseThrow(() -> new DomainNotFoundException("namespace.not_found", skill.getNamespaceId()));
        return namespace.getType() != NamespaceType.TEAM || memberOf(skill);
    }

    private boolean memberOf(Skill skill) {
        String userId = skill.isNamespaceOwned() ? skill.getMaintainerId() : skill.getOwnerId();
        return userId != null
                && members.findByNamespaceIdAndUserId(skill.getNamespaceId(), userId).isPresent();
    }
}
