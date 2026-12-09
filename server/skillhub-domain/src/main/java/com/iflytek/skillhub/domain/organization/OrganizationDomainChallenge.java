package com.iflytek.skillhub.domain.organization;

/** Plaintext DNS proof returned once to an authorized administrator. */
public record OrganizationDomainChallenge(
        OrganizationDomain claim,
        String proofToken
) {

    @Override
    public String toString() {
        return "OrganizationDomainChallenge[domainId=" + claim.getId() + ", proofToken=<redacted>]";
    }
}
