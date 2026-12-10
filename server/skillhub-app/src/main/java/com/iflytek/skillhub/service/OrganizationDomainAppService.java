package com.iflytek.skillhub.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.iflytek.skillhub.domain.audit.AuditLogService;
import com.iflytek.skillhub.domain.organization.OrganizationDomain;
import com.iflytek.skillhub.domain.organization.OrganizationDomainChallenge;
import com.iflytek.skillhub.domain.organization.OrganizationDomainProofResolver;
import com.iflytek.skillhub.domain.organization.OrganizationDomainService;
import com.iflytek.skillhub.domain.organization.OrganizationDomainStatus;
import com.iflytek.skillhub.domain.organization.OrganizationDomainVerificationMethod;
import com.iflytek.skillhub.dto.OrganizationDomainChallengeResponse;
import com.iflytek.skillhub.dto.OrganizationDomainResponse;
import com.iflytek.skillhub.observability.RequestIdAccessor;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrganizationDomainAppService {
    private final OrganizationDomainService domains;
    private final OrganizationDomainProofResolver resolver;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;
    private final TransactionTemplate verificationWrite;

    public OrganizationDomainAppService(OrganizationDomainService domains, OrganizationDomainProofResolver resolver,
            AuditLogService audit, RequestIdAccessor requestIds, Clock clock, PlatformTransactionManager transactions) {
        this.domains = domains;
        this.resolver = resolver;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
        this.verificationWrite = new TransactionTemplate(transactions);
    }

    public List<OrganizationDomainResponse> list(String org, String actor) {
        return domains.list(org, actor).stream().map(OrganizationDomainResponse::from).toList();
    }

    @Transactional
    public OrganizationDomainChallengeResponse create(String org, String domain, String actor) {
        var issued = domains.issueChallenge(org, domain, OrganizationDomainVerificationMethod.DNS_TXT, actor, clock.instant());
        return challenge(issued, actor, "ORGANIZATION_DOMAIN_CHALLENGE_ISSUED");
    }

    @Transactional
    public OrganizationDomainChallengeResponse reissue(String org, String id, long version, String actor) {
        return challenge(domains.reissueChallenge(org, id, version, actor, clock.instant()), actor,
                "ORGANIZATION_DOMAIN_CHALLENGE_REISSUED");
    }

    // DNS can block. Release the preflight transaction before lookup and reauthorize the write afterwards.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public OrganizationDomainResponse verify(String org, String id, String actor) {
        OrganizationDomain pending = domains.prepareVerification(org, id, actor, clock.instant());
        if (pending.getStatus() == OrganizationDomainStatus.VERIFIED) {
            return OrganizationDomainResponse.from(pending);
        }
        long version = pending.getVersion();
        List<String> values = resolver.resolveTxt(pending.verificationRecordName());
        return verificationWrite.execute(tx -> changed(domains.verifyAny(org, id, version, values, actor, clock),
                actor, "ORGANIZATION_DOMAIN_VERIFIED"));
    }

    @Transactional
    public OrganizationDomainResponse setDiscovery(String org, String id, boolean enabled, String actor) {
        return changed(domains.setDiscovery(org, id, enabled, actor, clock.instant()), actor,
                enabled ? "ORGANIZATION_DOMAIN_DISCOVERY_ENABLED" : "ORGANIZATION_DOMAIN_DISCOVERY_DISABLED");
    }

    @Transactional
    public OrganizationDomainResponse disable(String org, String id, String actor) {
        return changed(domains.disable(org, id, actor, clock.instant()), actor, "ORGANIZATION_DOMAIN_DISABLED");
    }

    private OrganizationDomainChallengeResponse challenge(OrganizationDomainChallenge issued, String actor, String action) {
        OrganizationDomain claim = issued.claim();
        if (issued.proofToken() != null) {
            record(actor, action, claim);
        }
        return new OrganizationDomainChallengeResponse(OrganizationDomainResponse.from(claim),
                issued.proofToken() == null ? null : claim.verificationRecordName(), issued.proofToken());
    }

    private OrganizationDomainResponse changed(OrganizationDomainService.Change change, String actor, String action) {
        if (change.changed()) {
            record(actor, action, change.claim());
        }
        return OrganizationDomainResponse.from(change.claim());
    }

    private void record(String actor, String action, OrganizationDomain claim) {
        String details = JsonNodeFactory.instance.objectNode().put("status", claim.getStatus().name())
                .put("discoveryEnabled", claim.isDiscoveryEnabled()).toString();
        audit.recordOrganizationAdministration(actor, action, claim.getOrganizationId(), claim.getId(),
                requestIds.current(), details);
    }
}
