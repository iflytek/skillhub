package com.iflytek.skillhub.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.iflytek.skillhub.domain.organization.OrganizationDomainProofLookupException;
import javax.naming.CommunicationException;
import javax.naming.NameNotFoundException;
import javax.naming.directory.BasicAttribute;
import javax.naming.directory.BasicAttributes;
import org.junit.jupiter.api.Test;

class JndiOrganizationDomainProofResolverTest {
    private static final String NAME = "_skillhub-verification.example.com";

    @Test
    void joinsCharacterStringsInsideOneRecordAndPreservesSeparateRecords() {
        var attribute = new BasicAttribute("TXT");
        attribute.add("one two");
        attribute.add("\"three \" \"four\"");
        attribute.add("single");
        attribute.add("\"contains\\\"quote\"");
        var records = new BasicAttributes();
        records.put(attribute);
        var resolver = new JndiOrganizationDomainProofResolver(name -> {
            assertThat(name).isEqualTo(NAME);
            return records;
        });
        assertThat(resolver.resolveTxt(NAME)).containsExactlyInAnyOrder("onetwo", "three four", "single", "contains\"quote");
    }

    @Test
    void missingNameOrTxtYieldsNoProofButTemporaryFailureIsRetryable() {
        var missing = new JndiOrganizationDomainProofResolver(name -> { throw new NameNotFoundException(); });
        var noTxt = new JndiOrganizationDomainProofResolver(name -> new BasicAttributes());
        var unavailable = new JndiOrganizationDomainProofResolver(name -> { throw new CommunicationException(); });
        assertThat(missing.resolveTxt(NAME)).isEmpty();
        assertThat(noTxt.resolveTxt(NAME)).isEmpty();
        assertThatThrownBy(() -> unavailable.resolveTxt(NAME)).isInstanceOf(OrganizationDomainProofLookupException.class)
                .hasMessage("error.organization.domain.dns-unavailable");
    }
}
