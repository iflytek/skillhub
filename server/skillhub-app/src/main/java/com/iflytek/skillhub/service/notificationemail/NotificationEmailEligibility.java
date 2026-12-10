package com.iflytek.skillhub.service.notificationemail;

import com.iflytek.skillhub.domain.namespace.*;
import com.iflytek.skillhub.domain.skill.*;
import com.iflytek.skillhub.domain.social.*;
import com.iflytek.skillhub.domain.user.UserAccountRepository;
import com.iflytek.skillhub.listener.RecipientResolver;
import com.iflytek.skillhub.notification.domain.NotificationCategory;
import com.iflytek.skillhub.notification.email.delivery.NotificationEmailItem;
import java.util.*;
import org.springframework.stereotype.Component;

/** Reuses the existing recipient and metadata access policies, without retaining private notification bodies. */
@Component
public class NotificationEmailEligibility {
    private final SkillRepository skills;
    private final NamespaceRepository namespaces;
    private final UserAccountRepository accounts;
    private final NamespaceAccessService namespaceAccess;
    private final SkillSubscriptionRepository subscriptions;
    private final SubscriptionMetadataAccessPolicy access;
    private final RecipientResolver recipients;
    private final NotificationEmailSuiteReviewEligibility suiteReviews;
    public NotificationEmailEligibility(SkillRepository skills, NamespaceRepository namespaces,
            UserAccountRepository accounts, NamespaceAccessService namespaceAccess,
            SkillSubscriptionRepository subscriptions, SubscriptionMetadataAccessPolicy access,
            RecipientResolver recipients, NotificationEmailSuiteReviewEligibility suiteReviews) {
        this.skills = skills;
        this.namespaces = namespaces;
        this.accounts = accounts;
        this.namespaceAccess = namespaceAccess;
        this.subscriptions = subscriptions;
        this.access = access;
        this.recipients = recipients;
        this.suiteReviews = suiteReviews;
    }

    public boolean eligible(NotificationEmailItem item) {
        String user = item.recipientId(), type = item.eventType();
        if (accounts.findById(user).filter(account -> account.isActive()).isEmpty()) {
            return false;
        }
        if ("PROFILE_REVIEW_SUBMITTED".equals(type)) {
            return recipients.resolvePlatformUserAdmins().contains(user);
        }
        if ("SUITE_REVIEW_SUBMITTED".equals(type)) {
            return item.category() == NotificationCategory.REVIEW
                    && suiteReviews.eligible(user, item.entityId());
        }
        if ("SUITE_REVIEW_APPROVED".equals(type) || "SUITE_REVIEW_REJECTED".equals(type)) {
            return item.category() == NotificationCategory.REVIEW
                    && suiteReviews.eligibleResult(user, item.entityId(), type);
        }
        Skill skill = item.skillId() == null ? null : skills.findById(item.skillId()).orElse(null);
        if (skill == null) {
            return false;
        }
        if ("PROMOTION_SUBMITTED".equals(type) || "REPORT_SUBMITTED".equals(type)) {
            return recipients.resolvePlatformSkillAdmins().contains(user);
        }
        if ("REVIEW_SUBMITTED".equals(type)) {
            return recipients.resolveNamespaceAdmins(skill.getNamespaceId()).contains(user);
        }
        var account = accounts.findById(user).orElse(null);
        var namespace = namespaces.findById(skill.getNamespaceId()).orElse(null);
        Map<Long, NamespaceRole> roles = namespaceAccess.findRole(skill.getNamespaceId(), user)
                                                 .map(role -> Map.of(skill.getNamespaceId(), role))
                                                 .orElse(Map.of());
        if (type.startsWith("SUBSCRIPTION_")) {
            if (subscriptions.findBySkillIdAndUserId(skill.getId(), user).isEmpty()) {
                return false;
            }
            return "SUBSCRIPTION_VERSION_YANKED".equals(type)
                    ? access.canAccessYankedPublication(skill, namespace, account, roles, true)
                    : access.canAccessCurrent(skill, namespace, account, roles);
        }
        return access.canAccessCurrent(skill, namespace, account, roles);
    }

    public String targetPath(NotificationEmailItem item) {
        return switch (item.eventType()) {
            case "PROFILE_REVIEW_SUBMITTED" -> "/dashboard/reviews?type=profile";
            case "REVIEW_SUBMITTED", "SUITE_REVIEW_SUBMITTED" -> "/dashboard/reviews/" + item.entityId();
            case "SUITE_REVIEW_APPROVED", "SUITE_REVIEW_REJECTED" -> "/dashboard/review-progress";
            case "PROMOTION_SUBMITTED" -> "/dashboard/promotions";
            case "REPORT_SUBMITTED" -> "/dashboard/reports";
            default -> skillPath(item.skillId());
        };
    }

    private String skillPath(Long id) {
        return skills.findById(id)
                .flatMap(skill
                        -> namespaces.findById(skill.getNamespaceId())
                                .map(namespace -> "/space/" + namespace.getSlug() + "/" + skill.getSlug()))
                .orElse("/dashboard/notifications");
    }
}
