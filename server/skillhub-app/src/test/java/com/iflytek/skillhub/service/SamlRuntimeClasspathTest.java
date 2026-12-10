package com.iflytek.skillhub.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.iflytek.skillhub.auth.connection.saml.SamlProtocolClient;
import java.io.StringReader;
import java.time.Clock;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;

/** The app resolves additional runtime dependencies beyond the auth module's protocol tests. */
class SamlRuntimeClasspathTest {
    @Test
    void appCanGenerateTheSigningCertificatePublishedInDraftMetadata() throws Exception {
        var protocol = new SamlProtocolClient(Clock.systemUTC());
        var pair = protocol.generateSigningKey();
        String metadata = protocol.exportMetadata("https://sp.example.test/saml/sp/company",
                "https://sp.example.test/api/v1/auth/enterprise/saml/company/acs", List.of(pair.certificate()));
        var descriptor = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader(metadata)));
        var certificates = descriptor.getElementsByTagNameNS("http://www.w3.org/2000/09/xmldsig#", "X509Certificate");
        assertThat(certificates.getLength()).isOne();
        assertThat(certificates.item(0).getTextContent().replaceAll("\\s", "")).isEqualTo(pair.certificate());
    }
}
