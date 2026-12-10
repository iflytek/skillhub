package com.iflytek.skillhub.auth.connection.saml;

import static com.iflytek.skillhub.auth.connection.saml.SamlProtocolException.Reason.*;
import static com.iflytek.skillhub.auth.connection.saml.SamlXml.*;

import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import javax.xml.stream.XMLOutputFactory;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.keycloak.dom.saml.v2.metadata.EndpointType;
import org.keycloak.dom.saml.v2.metadata.KeyDescriptorType;
import org.keycloak.dom.saml.v2.metadata.KeyTypes;
import org.keycloak.saml.BaseSAML2BindingBuilder;
import org.keycloak.saml.SPMetadataDescriptor;
import org.keycloak.saml.SignatureAlgorithm;
import org.keycloak.saml.processing.api.saml.v2.request.SAML2Request;
import org.keycloak.saml.processing.core.saml.v2.writers.SAMLMetadataWriter;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;

/** Organization-specific SP operations. The caller selects a permitted revision and stores all private material. */
@Component
public class SamlProtocolClient {
    private static final String UNSPECIFIED = "urn:oasis:names:tc:SAML:1.1:nameid-format:unspecified";
    private static final Set<String> BINDING_PARAMETERS = Set.of("SAMLRequest", "SAMLResponse", "RelayState", "SigAlg", "Signature");
    private final Clock clock;

    public SamlProtocolClient(Clock clock) {
        this.clock = clock;
    }

    public record CertificateInfo(String base64Der, String fingerprint, Instant notBefore, Instant notAfter,
                                  String publicKeyFingerprint) {}
    public record IdpMetadata(String issuer, String ssoUrl, List<CertificateInfo> certificates) {}
    public record SigningKey(String privateKeyPkcs8, String certificate) {
        @Override public String toString() { return "SigningKey[redacted]"; }
    }
    public record Identity(String issuer, String subject, String responseId, String assertionId, String email) {
        @Override public String toString() { return "Identity[redacted]"; }
    }

    public SigningKey generateSigningKey() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(3072);
            var pair = generator.generateKeyPair();
            Instant now = clock.instant();
            var name = new X500Name("CN=SkillHub SAML SP");
            var builder = new JcaX509v3CertificateBuilder(name, new BigInteger(159, new SecureRandom()).setBit(158),
                    Date.from(now.minusSeconds(60)), Date.from(now.plus(730, ChronoUnit.DAYS)), name, pair.getPublic());
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
            var cert = builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(pair.getPrivate()));
            return new SigningKey(Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                    Base64.getEncoder().encodeToString(cert.getEncoded()));
        } catch (GeneralSecurityException | java.io.IOException | org.bouncycastle.operator.OperatorCreationException e) {
            throw new SamlProtocolException(INVALID_SIGNING_KEY);
        }
    }

    static X509Certificate certificate(String value) {
        require(value != null && value.length() <= 32768, INVALID_CERTIFICATE);
        try {
            byte[] der = Base64.getDecoder().decode(value);
            var cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
            require(Arrays.equals(der, cert.getEncoded()) && cert.getPublicKey() instanceof RSAKey rsa
                    && rsa.getModulus().bitLength() >= 2048 && (cert.getKeyUsage() == null || cert.getKeyUsage()[0]), INVALID_CERTIFICATE);
            return cert;
        } catch (CertificateException | IllegalArgumentException malformed) {
            throw new SamlProtocolException(INVALID_CERTIFICATE);
        }
    }

    public CertificateInfo describeCertificate(String base64Der) {
        var cert = certificate(base64Der);
        try {
            byte[] der = cert.getEncoded();
            var sha256 = MessageDigest.getInstance("SHA-256");
            var hex = HexFormat.of().withUpperCase();
            return new CertificateInfo(Base64.getEncoder().encodeToString(der), hex.formatHex(sha256.digest(der)),
                    cert.getNotBefore().toInstant(), cert.getNotAfter().toInstant(),
                    hex.formatHex(sha256.digest(cert.getPublicKey().getEncoded())));
        } catch (GeneralSecurityException unavailable) {
            throw new SamlProtocolException(INVALID_CERTIFICATE);
        }
    }

    public IdpMetadata importMetadata(String xml) {
        require(xml != null && xml.length() <= MAX_BYTES, INVALID_METADATA);
        Element root = parse(xml.getBytes(StandardCharsets.UTF_8), INVALID_METADATA);
        // Metadata is a local upload. Do not resolve external descriptions or trust keys via references.
        require(root.getElementsByTagNameNS(METADATA, "AdditionalMetadataLocation").getLength() == 0
                && root.getElementsByTagNameNS(DS, "RetrievalMethod").getLength() == 0
                && root.getElementsByTagNameNS("http://www.w3.org/2009/xmldsig11#", "KeyInfoReference").getLength() == 0
                && root.getElementsByTagNameNS("http://www.w3.org/2001/XInclude", "*").getLength() == 0, INVALID_METADATA);
        var references = root.getElementsByTagNameNS(DS, "Reference");
        for (int i = 0; i < references.getLength(); i++) {
            String reference = ((Element) references.item(i)).getAttribute("URI");
            require(reference.isEmpty() || reference.startsWith("#"), INVALID_METADATA);
        }
        Instant now = clock.instant();
        var roles = root.getElementsByTagNameNS(METADATA, "IDPSSODescriptor");
        require(roles.getLength() == 1, INVALID_METADATA);
        var idp = (Element) roles.item(0);
        var entity = (Element) idp.getParentNode();
        require(is(entity, METADATA, "EntityDescriptor"), INVALID_METADATA);
        checkExpiry(idp, now);
        checkExpiry(entity, now);
        for (var ancestor = entity.getParentNode(); ancestor instanceof Element group; ancestor = group.getParentNode()) {
            require(is(group, METADATA, "EntitiesDescriptor"), INVALID_METADATA);
            checkExpiry(group, now);
        }
        String issuer = entity.getAttribute("entityID");
        require(issuer.length() <= 512 && uri(issuer, INVALID_METADATA).isAbsolute(), INVALID_METADATA);
        require(Arrays.asList(idp.getAttribute("protocolSupportEnumeration").split("\\s+")).contains(PROTOCOL), INVALID_METADATA);
        var endpoints = children(idp, METADATA, "SingleSignOnService").stream()
                .filter(e -> REDIRECT.equals(e.getAttribute("Binding"))).toList();
        require(endpoints.size() == 1, INVALID_ENDPOINT);
        String endpoint = endpoints.getFirst().getAttribute("Location");
        requireHttps(endpoint);
        var certs = new LinkedHashMap<String, CertificateInfo>();
        for (var descriptor : children(idp, METADATA, "KeyDescriptor")) {
            String use = descriptor.getAttribute("use");
            if (use.equals("encryption")) continue;
            require(use.isEmpty() || use.equals("signing"), INVALID_CERTIFICATE);
            var info = one(descriptor, DS, "KeyInfo", INVALID_CERTIFICATE);
            var data = one(info, DS, "X509Data", INVALID_CERTIFICATE);
            // A chain is not a list of independently trusted IdP signers.
            var cert = one(data, DS, "X509Certificate", INVALID_CERTIFICATE);
            var description = describeCertificate(text(cert, INVALID_CERTIFICATE).replaceAll("[ \\t\\r\\n]", ""));
            require(!now.isBefore(description.notBefore()) && !now.isAfter(description.notAfter()), INVALID_CERTIFICATE);
            certs.put(description.fingerprint(), description);
        }
        require(!certs.isEmpty() && certs.size() <= 2, INVALID_CERTIFICATE);
        return new IdpMetadata(issuer, endpoint, List.copyOf(certs.values()));
    }

    private static void checkExpiry(Element element, Instant now) {
        if (element.hasAttribute("validUntil")) require(now.isBefore(time(element, "validUntil", INVALID_METADATA)), INVALID_METADATA);
    }

    private static URI uri(String value, SamlProtocolException.Reason reason) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new SamlProtocolException(reason);
        }
    }

    private static void requireHttps(String value) {
        require(value != null && value.length() <= 2048, INVALID_ENDPOINT);
        URI uri = uri(value, INVALID_ENDPOINT);
        require("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                && uri.getRawFragment() == null && uri.getPort() != 0 && uri.getPort() <= 65535, INVALID_ENDPOINT);
        if (uri.getRawQuery() != null) {
            for (String parameter : uri.getRawQuery().split("&")) {
                String name = URLDecoder.decode(parameter.split("=", 2)[0], StandardCharsets.UTF_8);
                require(!BINDING_PARAMETERS.contains(name), INVALID_ENDPOINT);
            }
        }
    }

    public String exportMetadata(String entityId, String acs, List<String> certificates) {
        requireHttps(acs);
        require(certificates != null && !certificates.isEmpty(), INVALID_CERTIFICATE);
        var keys = new ArrayList<KeyDescriptorType>();
        try {
            for (var encoded : certificates) {
                var cert = describeCertificate(encoded);
                var info = SPMetadataDescriptor.buildKeyInfoElement(cert.fingerprint(), cert.base64Der());
                keys.add(SPMetadataDescriptor.buildKeyDescriptorType(info, KeyTypes.SIGNING));
            }
            var descriptor = SPMetadataDescriptor.buildSPDescriptor(List.of(new EndpointType(URI.create(POST), URI.create(acs))),
                    List.of(), true, false, false, entityId, UNSPECIFIED, keys, List.of());
            var out = new StringWriter();
            var writer = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(out);
            new SAMLMetadataWriter(writer).writeEntityDescriptor(descriptor);
            writer.close();
            return out.toString();
        } catch (javax.xml.parsers.ParserConfigurationException | javax.xml.stream.XMLStreamException
                 | org.keycloak.saml.common.exceptions.ProcessingException e) {
            throw new SamlProtocolException(INVALID_METADATA);
        }
    }

    public URI loginUri(String entityId, String acs, String ssoUrl, String requestId, String relayState, String privateKeyPkcs8) {
        requireHttps(acs);
        requireHttps(ssoUrl);
        require(requestId != null && requestId.matches("[A-Za-z_][A-Za-z0-9_.-]{0,255}")
                && relayState != null && relayState.matches("[A-Za-z0-9._~-]{1,80}"), INVALID_RESPONSE);
        require(privateKeyPkcs8 != null && privateKeyPkcs8.length() <= 16384, INVALID_SIGNING_KEY);
        byte[] der = null;
        try {
            der = Base64.getDecoder().decode(privateKeyPkcs8);
            var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
            require(key instanceof RSAKey rsa && rsa.getModulus().bitLength() >= 2048, INVALID_SIGNING_KEY);
            var factory = new SAML2Request();
            var request = factory.createAuthnRequestType(requestId, acs, ssoUrl, entityId);
            request.setNameIDPolicy(null); // The IdP application chooses its agreed identifier format.
            var binding = new BaseSAML2BindingBuilder<>();
            binding.signWith(null, key, null);
            binding.signatureAlgorithm(SignatureAlgorithm.RSA_SHA256);
            binding.signDocument();
            binding.relayState(relayState);
            return binding.redirectBinding(SAML2Request.convert(request)).requestURI(ssoUrl);
        } catch (java.security.spec.InvalidKeySpecException | java.security.NoSuchAlgorithmException | IllegalArgumentException invalidKey) {
            throw new SamlProtocolException(INVALID_SIGNING_KEY);
        } catch (org.keycloak.saml.common.exceptions.ConfigurationException | org.keycloak.saml.common.exceptions.ProcessingException
                 | org.keycloak.saml.common.exceptions.ParsingException | java.io.IOException invalid) {
            throw new SamlProtocolException(INVALID_RESPONSE);
        } finally {
            if (der != null) Arrays.fill(der, (byte) 0);
        }
    }

    public Identity validate(String responseBase64, String requestId, String entityId, String acs,
                             String idpIssuer, List<String> certificates, String subjectAttribute) {
        return SamlResponseValidator.validate(responseBase64, requestId, entityId, acs, idpIssuer, certificates,
                subjectAttribute, clock.instant());
    }
}
