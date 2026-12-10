package com.iflytek.skillhub.auth.connection.saml;

import static com.iflytek.skillhub.auth.connection.saml.SamlProtocolException.Reason.*;
import static com.iflytek.skillhub.auth.connection.saml.SamlXml.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMSignContext;
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec;
import javax.xml.crypto.dsig.spec.TransformParameterSpec;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.w3c.dom.Element;

class SamlProtocolClientTest {
    private static final String IDP = "https://idp.test/realms/employees";
    private static final String SSO = IDP + "/protocol/saml";
    private static final String SP = "https://sp.test/hub/saml/sp/team-a";
    private static final String ACS = "https://sp.test/hub/api/v1/auth/enterprise/saml/team-a/acs";
    private static final Instant NOW = Instant.parse("2030-05-01T10:30:00Z");
    private static final SamlProtocolClient client = new SamlProtocolClient(Clock.fixed(NOW, ZoneOffset.UTC));
    private static SamlProtocolClient.SigningKey first;
    private static SamlProtocolClient.SigningKey next;

    @BeforeAll
    static void createSigningKeys() {
        first = client.generateSigningKey();
        next = client.generateSigningKey();
    }

    @Test
    void redirectQueryAuthenticatesRequestAndOpaqueRelayState() throws Exception {
        var location = client.loginUri(SP, ACS, SSO, "_request", "opaque-state", first.privateKeyPkcs8());
        String query = location.getRawQuery();
        assertThat(location.toASCIIString()).startsWith(SSO + "?SAMLRequest=");
        assertThat(query).contains("&RelayState=opaque-state&SigAlg=");
        var parameters = new HashMap<String, String>();
        for (var field : query.split("&")) {
            var parts = field.split("=", 2);
            parameters.put(parts[0], URLDecoder.decode(parts[1], UTF_8));
        }
        assertThat(parameters.get("SigAlg")).isEqualTo(SignatureMethod.RSA_SHA256);
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(SamlProtocolClient.certificate(first.certificate()));
        signature.update(query.substring(0, query.lastIndexOf("&Signature=")).getBytes(UTF_8));
        assertThat(signature.verify(Base64.getDecoder().decode(parameters.get("Signature")))).isTrue();
        var inflater = new Inflater(true);
        try (var in = new InflaterInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(parameters.get("SAMLRequest"))), inflater)) {
            var request = parse(in.readAllBytes(), INVALID_RESPONSE);
            assertThat(request.getAttribute("ID")).isEqualTo("_request");
            assertThat(request.getAttribute("ProtocolBinding")).isEqualTo(POST);
            assertThat(request.getAttribute("AssertionConsumerServiceURL")).isEqualTo(ACS);
            assertThat(request.getAttribute("Destination")).isEqualTo(SSO);
            assertThat(one(request, ASSERTION, "Issuer", INVALID_RESPONSE).getTextContent()).isEqualTo(SP);
        } finally {
            inflater.end();
        }
    }

    @Test
    void metadataExchangesOnlyPublicSigningCertificatesAndSelectedBindings() throws Exception {
        var xml = client.exportMetadata(SP, ACS, List.of(first.certificate(), next.certificate()));
        var entity = parse(xml.getBytes(UTF_8), INVALID_METADATA);
        assertThat(entity.getAttribute("entityID")).isEqualTo(SP);
        var descriptor = one(entity, METADATA, "SPSSODescriptor", INVALID_METADATA);
        assertThat(descriptor.getAttribute("AuthnRequestsSigned")).isEqualTo("true");
        assertThat(one(descriptor, METADATA, "AssertionConsumerService", INVALID_METADATA).getAttribute("Location")).isEqualTo(ACS);
        assertThat(children(descriptor, METADATA, "KeyDescriptor")).hasSize(2);
        assertThat(xml).contains(first.certificate(), next.certificate()).doesNotContain(first.privateKeyPkcs8(), next.privateKeyPkcs8());
        var meta = client.importMetadata(metadata(first.certificate(), REDIRECT));
        assertThat(meta.issuer()).isEqualTo(IDP);
        assertThat(meta.ssoUrl()).isEqualTo(SSO);
        var info = meta.certificates().getFirst();
        assertThat(info.base64Der()).isEqualTo(first.certificate());
        var sha256 = MessageDigest.getInstance("SHA-256");
        var hex = HexFormat.of().withUpperCase();
        var certificate = SamlProtocolClient.certificate(first.certificate());
        assertThat(info.fingerprint()).isEqualTo(hex.formatHex(sha256.digest(certificate.getEncoded())));
        assertThat(info.publicKeyFingerprint()).isEqualTo(hex.formatHex(sha256.digest(certificate.getPublicKey().getEncoded())));
        assertThat(info.notBefore()).isBefore(NOW);
        assertThat(info.notAfter()).isAfter(NOW);
    }

    @Test
    void previewRejectsUnsupportedBindingAmbiguousEntitiesAndExpiredCertificates() {
        String valid = metadata(first.certificate(), REDIRECT);
        rejects(INVALID_ENDPOINT, () -> client.importMetadata(metadata(first.certificate(), POST)));
        rejects(INVALID_METADATA, () -> client.importMetadata("<EntitiesDescriptor xmlns=\"" + METADATA + "\">"
                + valid + valid + "</EntitiesDescriptor>"));
        String remote = "<AdditionalMetadataLocation namespace=\"urn:example\">https://metadata.example.test/archive</AdditionalMetadataLocation>";
        rejects(INVALID_METADATA, () -> client.importMetadata(valid.replace("</EntityDescriptor>", remote + "</EntityDescriptor>")));
        rejects(INVALID_METADATA, () -> client.importMetadata(valid.replace("entityID=", "validUntil=\"2029-01-01T00:00:00Z\" entityID=")));
        var future = new SamlProtocolClient(Clock.fixed(NOW.plusSeconds(731L * 86400), ZoneOffset.UTC));
        rejects(INVALID_CERTIFICATE, () -> future.importMetadata(valid));
        assertThat(future.describeCertificate(first.certificate()).notAfter()).isBefore(NOW.plusSeconds(731L * 86400));
    }

    @ParameterizedTest
    @CsvSource({"true,false", "false,true", "true,true"})
    void verifiesEachSupportedSignatureArrangement(boolean responseSigned, boolean assertionSigned) throws Exception {
        String encoded = response(responseSigned ? next : null, assertionSigned ? first : null, xml -> {});
        var identity = validate(encoded, List.of(first.certificate(), next.certificate()), null);
        assertThat(identity.issuer()).isEqualTo(IDP);
        assertThat(identity.subject()).isEqualTo("staff:001");
        assertThat(identity.email()).isEqualTo("employee@example.test");
        assertThat(identity.assertionId()).isEqualTo("_assertion");
        assertThat(identity.responseId()).isEqualTo(responseSigned ? "_response" : null);
    }

    @Test
    void bothSignaturesMustRemainTrustedDuringKeyRollover() throws Exception {
        String signed = response(next, first, xml -> {});
        rejects(INVALID_RESPONSE, () -> validate(signed, List.of(next.certificate()), null));
        rejects(INVALID_RESPONSE, () -> validate(signed, List.of(first.certificate()), null));
        String unsigned = response(null, null, xml -> {});
        rejects(INVALID_RESPONSE, () -> validate(unsigned, List.of(first.certificate()), null));
    }

    @Test
    void assertionOnlyCorrelationComesFromTheSignedBearer() throws Exception {
        for (String attribute : List.of("InResponseTo", "Recipient")) {
            String encoded = response(null, first, root -> descendant(root, "SubjectConfirmationData").setAttribute(attribute, "other"));
            rejects(INVALID_RESPONSE, () -> validate(encoded, List.of(first.certificate()), null));
        }
        String encoded = response(null, first, root -> {});
        rejects(INVALID_RESPONSE, () -> client.validate(encoded, null, SP, ACS, IDP, List.of(first.certificate()), null));
        rejects(INVALID_RESPONSE, () -> client.validate(encoded, "_request", SP, ACS, "https://other.test", List.of(first.certificate()), null));
        rejects(INVALID_RESPONSE, () -> client.validate(encoded, "_request", SP, ACS + "/other", IDP, List.of(first.certificate()), null));
    }

    @Test
    void everyAudienceRestrictionMustAllowTheConfiguredSp() throws Exception {
        String encoded = response(first, null, root -> {
            var condition = descendant(root, "Conditions");
            var second = condition.getOwnerDocument().createElementNS(ASSERTION, "s:AudienceRestriction");
            var audience = condition.getOwnerDocument().createElementNS(ASSERTION, "s:Audience");
            audience.setTextContent("https://other-sp.test");
            second.appendChild(audience);
            condition.appendChild(second);
        });
        rejects(INVALID_RESPONSE, () -> validate(encoded, List.of(first.certificate()), null));
    }

    @Test
    void localAgeAndExclusiveBearerExpiryApplyEvenWithLongIdpConditions() throws Exception {
        String tooOld = response(first, null, root -> descendant(root, "Assertion").setAttribute("IssueInstant", NOW.minusSeconds(361).toString()));
        rejects(INVALID_RESPONSE, () -> validate(tooOld, List.of(first.certificate()), null));
        String expired = response(first, null, root -> descendant(root, "SubjectConfirmationData").setAttribute("NotOnOrAfter", NOW.minusSeconds(60).toString()));
        rejects(INVALID_RESPONSE, () -> validate(expired, List.of(first.certificate()), null));
        String withinSkew = response(first, null, root -> descendant(root, "SubjectConfirmationData").setAttribute("NotOnOrAfter", NOW.minusSeconds(59).toString()));
        assertThat(validate(withinSkew, List.of(first.certificate()), null).subject()).isEqualTo("staff:001");
    }

    @Test
    void acceptsOnlyAnUnambiguousStableNameOrConfiguredSingleValue() throws Exception {
        String transientId = response(null, first, root -> descendant(root, "NameID").setAttribute("Format", "urn:oasis:names:tc:SAML:2.0:nameid-format:transient"));
        rejects(INVALID_SUBJECT, () -> validate(transientId, List.of(first.certificate()), null));
        assertThat(validate(transientId, List.of(first.certificate()), "employeeId").subject()).isEqualTo("007");
        String multi = response(null, first, root -> {
            var id = descendant(root, "Attribute");
            id.appendChild(descendant(id, "AttributeValue").cloneNode(true));
        });
        rejects(INVALID_SUBJECT, () -> validate(multi, List.of(first.certificate()), "employeeId"));
        rejects(INVALID_SUBJECT, () -> validate(transientId, List.of(first.certificate()), "unknown"));
    }

    @Test
    void successRequiresAValidIdpStatusAndActiveConditions() throws Exception {
        String declined = response(first, null, root -> {
            var code = (Element) root.getElementsByTagNameNS(PROTOCOL, "StatusCode").item(0);
            code.setAttribute("Value", "urn:oasis:names:tc:SAML:2.0:status:Responder");
        });
        rejects(INVALID_RESPONSE, () -> validate(declined, List.of(first.certificate()), null));
        String future = response(null, first, root -> descendant(root, "Conditions").setAttribute("NotBefore", NOW.plusSeconds(61).toString()));
        rejects(INVALID_RESPONSE, () -> validate(future, List.of(first.certificate()), null));
        String expiredSession = response(first, null, root -> descendant(root, "AuthnStatement").setAttribute("SessionNotOnOrAfter", NOW.minusSeconds(60).toString()));
        rejects(INVALID_RESPONSE, () -> validate(expiredSession, List.of(first.certificate()), null));
    }

    private static void rejects(SamlProtocolException.Reason expected, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(SamlProtocolException.class, ex -> assertThat(ex.reason()).isEqualTo(expected));
    }

    private static SamlProtocolClient.Identity validate(String encoded, List<String> trusted, String attribute) {
        return client.validate(encoded, "_request", SP, ACS, IDP, trusted, attribute);
    }

    private static String metadata(String cert, String binding) {
        return """
            <EntityDescriptor xmlns="%s" xmlns:ds="%s" entityID="%s"><IDPSSODescriptor protocolSupportEnumeration="%s">
            <KeyDescriptor use="signing"><ds:KeyInfo><ds:X509Data><ds:X509Certificate>%s</ds:X509Certificate></ds:X509Data></ds:KeyInfo></KeyDescriptor>
            <SingleSignOnService Binding="%s" Location="%s"/></IDPSSODescriptor></EntityDescriptor>
            """.formatted(METADATA, DS, IDP, PROTOCOL, cert, binding, SSO);
    }

    private static Element descendant(Element root, String name) {
        return (Element) root.getElementsByTagNameNS(ASSERTION, name).item(0);
    }

    private static String response(SamlProtocolClient.SigningKey outer, SamlProtocolClient.SigningKey inner,
                                   Consumer<Element> configure) throws Exception {
        String fixture = """
            <p:Response xmlns:p="%s" xmlns:s="%s" Version="2.0" ID="_response" IssueInstant="%s" Destination="%s" InResponseTo="_request">
              <s:Issuer>%s</s:Issuer><p:Status><p:StatusCode Value="urn:oasis:names:tc:SAML:2.0:status:Success"/></p:Status>
              <s:Assertion ID="_assertion" Version="2.0" IssueInstant="%s"><s:Issuer>%s</s:Issuer>
                <s:Subject><s:NameID>staff:001</s:NameID><s:SubjectConfirmation Method="urn:oasis:names:tc:SAML:2.0:cm:bearer">
                <s:SubjectConfirmationData Recipient="%s" InResponseTo="_request" NotOnOrAfter="%s"/></s:SubjectConfirmation></s:Subject>
                <s:Conditions NotBefore="%s" NotOnOrAfter="%s"><s:AudienceRestriction><s:Audience>%s</s:Audience>
                <s:Audience>https://also-an-audience.test</s:Audience></s:AudienceRestriction></s:Conditions>
                <s:AuthnStatement AuthnInstant="%s"><s:AuthnContext><s:AuthnContextClassRef>urn:oasis:names:tc:SAML:2.0:ac:classes:Password</s:AuthnContextClassRef></s:AuthnContext></s:AuthnStatement>
                <s:AttributeStatement><s:Attribute Name="employeeId"><s:AttributeValue>007</s:AttributeValue></s:Attribute>
                <s:Attribute Name="Email"><s:AttributeValue>employee@example.test</s:AttributeValue></s:Attribute></s:AttributeStatement>
              </s:Assertion></p:Response>
            """.formatted(PROTOCOL, ASSERTION, NOW, ACS, IDP, NOW, IDP, ACS, NOW.plusSeconds(600), NOW,
                NOW.plusSeconds(86400), SP, NOW);
        Element root = parse(fixture.getBytes(UTF_8), INVALID_RESPONSE);
        configure.accept(root);
        if (inner != null) sign(descendant(root, "Assertion"), inner);
        if (outer != null) sign(root, outer);
        var bytes = new ByteArrayOutputStream();
        TransformerFactory.newDefaultInstance().newTransformer().transform(new DOMSource(root), new StreamResult(bytes));
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    private static void sign(Element element, SamlProtocolClient.SigningKey signer) throws Exception {
        var factory = XMLSignatureFactory.getInstance("DOM");
        var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(signer.privateKeyPkcs8())));
        element.setIdAttribute("ID", true);
        var ref = factory.newReference("#" + element.getAttribute("ID"), factory.newDigestMethod(DigestMethod.SHA256, null),
                List.of(factory.newTransform(Transform.ENVELOPED, (TransformParameterSpec) null),
                        factory.newTransform(CanonicalizationMethod.EXCLUSIVE, (TransformParameterSpec) null)), null, null);
        var info = factory.newSignedInfo(factory.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE, (C14NMethodParameterSpec) null),
                factory.newSignatureMethod(SignatureMethod.RSA_SHA256, null), List.of(ref));
        var issuer = one(element, ASSERTION, "Issuer", INVALID_RESPONSE);
        var context = new DOMSignContext(key, element, issuer.getNextSibling());
        context.setDefaultNamespacePrefix("ds");
        factory.newXMLSignature(info, null).sign(context);
    }
}
