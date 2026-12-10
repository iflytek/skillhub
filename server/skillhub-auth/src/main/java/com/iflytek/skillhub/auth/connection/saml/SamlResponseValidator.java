package com.iflytek.skillhub.auth.connection.saml;

import static com.iflytek.skillhub.auth.connection.saml.SamlProtocolException.Reason.INVALID_RESPONSE;
import static com.iflytek.skillhub.auth.connection.saml.SamlProtocolException.Reason.INVALID_SUBJECT;
import static com.iflytek.skillhub.auth.connection.saml.SamlXml.*;

import java.io.IOException;
import java.security.PublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.crypto.MarshalException;
import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignatureException;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.Source;
import javax.xml.transform.dom.DOMSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.keycloak.rotation.HardcodedKeyLocator;
import org.keycloak.saml.processing.core.util.XMLSignatureUtil;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/** Validates a bounded SAML Web SSO response against the exact trust and request of one server-side transaction. */
final class SamlResponseValidator {
    private static final Pattern ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]{0,255}");
    private static final Set<String> CANONICALIZATION = Set.of(CanonicalizationMethod.EXCLUSIVE,
            CanonicalizationMethod.INCLUSIVE, CanonicalizationMethod.INCLUSIVE_11);
    private static final Set<String> SIGNATURE_METHODS = Set.of(SignatureMethod.RSA_SHA256, SignatureMethod.RSA_SHA384, SignatureMethod.RSA_SHA512);
    private static final Set<String> DIGEST_METHODS = Set.of(DigestMethod.SHA256, DigestMethod.SHA384, DigestMethod.SHA512);
    private static final Set<String> EMAIL_NAMES = Set.of("Email", "email", "mail", "urn:oid:0.9.2342.19200300.100.1.3");
    private static final int SKEW_SECONDS = 60;
    private static final int MAX_AGE_SECONDS = 300;
    private static final Schema RESPONSE_SCHEMA = responseSchema();

    private SamlResponseValidator() {}

    private static Schema responseSchema() {
        // Load the toolkit's complete schemas in dependency order. External DTDs in their historical headers
        // and remote schema locations are unnecessary. Only this fixed classpath input may have a DOCTYPE.
        var paths = List.of("/schema/w3c/xmldsig/xmldsig-core-schema.xsd", "/schema/w3c/xmlenc/xenc-schema.xsd",
                "/schema/saml/v2/saml-schema-assertion-2.0.xsd", "/schema/saml/v2/saml-schema-protocol-2.0.xsd");
        try {
            var parserFactory = DocumentBuilderFactory.newDefaultNSInstance();
            parserFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            parserFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            var parser = parserFactory.newDocumentBuilder();
            var sources = new ArrayList<Source>();
            for (var path : paths) {
                try (var stream = XMLSignatureUtil.class.getResourceAsStream(path)) {
                    if (stream == null) throw new IllegalStateException("Missing bundled SAML schema");
                    sources.add(new DOMSource(parser.parse(stream), path));
                }
            }
            var factory = SchemaFactory.newDefaultInstance();
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            return factory.newSchema(sources.toArray(Source[]::new));
        } catch (ParserConfigurationException | SAXException | IOException unavailable) {
            throw new IllegalStateException("Bundled SAML schemas unavailable", unavailable);
        }
    }

    static SamlProtocolClient.Identity validate(String encoded, String requestId, String entityId, String acs,
            String issuer, List<String> certificates, String subjectAttribute, Instant now) {
        require(encoded != null && encoded.length() <= (MAX_BYTES + 2) / 3 * 4 && requestId != null
                && ID.matcher(requestId).matches() && entityId != null && !entityId.isBlank() && acs != null && !acs.isBlank()
                && issuer != null && !issuer.isBlank(), INVALID_RESPONSE);
        Element response;
        try {
            response = parse(Base64.getDecoder().decode(encoded), INVALID_RESPONSE);
            require(is(response, PROTOCOL, "Response"), INVALID_RESPONSE);
            var validator = RESPONSE_SCHEMA.newValidator();
            validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            validator.validate(new DOMSource(response));
        } catch (IllegalArgumentException | SAXException | IOException malformed) {
            throw new SamlProtocolException(INVALID_RESPONSE);
        }
        require(response.getElementsByTagNameNS(ASSERTION, "Assertion").getLength() == 1
                && response.getElementsByTagNameNS(ASSERTION, "EncryptedAssertion").getLength() == 0, INVALID_RESPONSE);
        Element assertion = one(response, ASSERTION, "Assertion", INVALID_RESPONSE);
        checkIds(response);
        String responseId = messageId(response, now);
        String assertionId = messageId(assertion, now);
        var keys = validKeys(certificates, now);
        boolean signedResponse = verifySignature(response, keys);
        boolean signedAssertion = verifySignature(assertion, keys);
        int signatures = (signedResponse ? 1 : 0) + (signedAssertion ? 1 : 0);
        require(signatures > 0 && signatures == response.getElementsByTagNameNS(DS, "Signature").getLength(), INVALID_RESPONSE);

        require(requestId.equals(response.getAttribute("InResponseTo")) && acs.equals(response.getAttribute("Destination"))
                && issuer.equals(text(one(response, ASSERTION, "Issuer", INVALID_RESPONSE), INVALID_RESPONSE))
                && issuer.equals(text(one(assertion, ASSERTION, "Issuer", INVALID_RESPONSE), INVALID_RESPONSE)), INVALID_RESPONSE);
        Element status = one(one(response, PROTOCOL, "Status", INVALID_RESPONSE), PROTOCOL, "StatusCode", INVALID_RESPONSE);
        require("urn:oasis:names:tc:SAML:2.0:status:Success".equals(status.getAttribute("Value"))
                && children(status, PROTOCOL, "StatusCode").isEmpty(), INVALID_RESPONSE);
        checkConditions(one(assertion, ASSERTION, "Conditions", INVALID_RESPONSE), entityId, now);
        var authn = one(assertion, ASSERTION, "AuthnStatement", INVALID_RESPONSE);
        require(!time(authn, "AuthnInstant", INVALID_RESPONSE).isAfter(now.plusSeconds(SKEW_SECONDS)), INVALID_RESPONSE);
        if (authn.hasAttribute("SessionNotOnOrAfter")) unexpired(authn, "SessionNotOnOrAfter", now);
        var subject = one(assertion, ASSERTION, "Subject", INVALID_SUBJECT);
        // Even with an unsigned envelope the signed bearer confirmation independently binds this assertion to the ACS and request.
        var confirmation = one(subject, ASSERTION, "SubjectConfirmation", INVALID_RESPONSE);
        require("urn:oasis:names:tc:SAML:2.0:cm:bearer".equals(confirmation.getAttribute("Method"))
                && children(confirmation, ASSERTION, "NameID").isEmpty() && children(confirmation, ASSERTION, "BaseID").isEmpty()
                && children(confirmation, ASSERTION, "EncryptedID").isEmpty(), INVALID_RESPONSE);
        var data = one(confirmation, ASSERTION, "SubjectConfirmationData", INVALID_RESPONSE);
        require(!data.hasAttribute("NotBefore") && requestId.equals(data.getAttribute("InResponseTo"))
                && acs.equals(data.getAttribute("Recipient")), INVALID_RESPONSE);
        unexpired(data, "NotOnOrAfter", now);

        String stable = null;
        if (subjectAttribute == null) {
            var name = one(subject, ASSERTION, "NameID", INVALID_SUBJECT);
            String format = name.getAttribute("Format");
            require(format.isEmpty() || "urn:oasis:names:tc:SAML:2.0:nameid-format:persistent".equals(format)
                    || "urn:oasis:names:tc:SAML:1.1:nameid-format:unspecified".equals(format), INVALID_SUBJECT);
            require((!name.hasAttribute("NameQualifier") || issuer.equals(name.getAttribute("NameQualifier")))
                    && (!name.hasAttribute("SPNameQualifier") || entityId.equals(name.getAttribute("SPNameQualifier"))), INVALID_SUBJECT);
            stable = text(name, INVALID_SUBJECT);
        }
        String email = null;
        for (var statement : children(assertion, ASSERTION, "AttributeStatement")) {
            for (var attribute : children(statement, ASSERTION, "Attribute")) {
                String name = attribute.getAttribute("Name");
                if (name.equals(subjectAttribute)) {
                    require(stable == null, INVALID_SUBJECT);
                    stable = text(one(attribute, ASSERTION, "AttributeValue", INVALID_SUBJECT), INVALID_SUBJECT);
                }
                if (EMAIL_NAMES.contains(name)) {
                    require(email == null, INVALID_SUBJECT);
                    email = text(one(attribute, ASSERTION, "AttributeValue", INVALID_SUBJECT), INVALID_SUBJECT);
                    require(email.length() <= 320 && email.codePoints().noneMatch(Character::isISOControl), INVALID_SUBJECT);
                }
            }
        }
        require(stable != null && !stable.isBlank() && stable.length() <= 1024 && stable.equals(stable.strip())
                && stable.codePoints().noneMatch(Character::isISOControl), INVALID_SUBJECT);
        return new SamlProtocolClient.Identity(issuer, stable, signedResponse ? responseId : null, assertionId,
                email == null || email.isBlank() ? null : email);
    }

    private static void checkIds(Element response) {
        var ids = new HashSet<String>();
        var elements = response.getOwnerDocument().getElementsByTagName("*");
        for (int i = 0; i < elements.getLength(); i++) {
            var attributes = elements.item(i).getAttributes();
            for (int j = 0; j < attributes.getLength(); j++) {
                var attr = attributes.item(j);
                if ("id".equalsIgnoreCase(attr.getLocalName())) require(ids.add(attr.getNodeValue()), INVALID_RESPONSE);
            }
        }
    }

    private static String messageId(Element element, Instant now) {
        String id = element.getAttribute("ID");
        Instant issued = time(element, "IssueInstant", INVALID_RESPONSE);
        require("2.0".equals(element.getAttribute("Version")) && ID.matcher(id).matches()
                && !issued.isAfter(now.plusSeconds(SKEW_SECONDS)) && !issued.isBefore(now.minusSeconds(MAX_AGE_SECONDS + SKEW_SECONDS)), INVALID_RESPONSE);
        element.setIdAttribute("ID", true);
        return id;
    }

    private static List<PublicKey> validKeys(List<String> certificates, Instant now) {
        require(certificates != null && !certificates.isEmpty() && certificates.size() <= 2, INVALID_RESPONSE);
        var keys = new ArrayList<PublicKey>();
        for (String encoded : certificates) {
            var cert = SamlProtocolClient.certificate(encoded);
            if (!now.isBefore(cert.getNotBefore().toInstant()) && !now.isAfter(cert.getNotAfter().toInstant())) keys.add(cert.getPublicKey());
        }
        require(!keys.isEmpty(), INVALID_RESPONSE);
        return keys;
    }

    private static boolean verifySignature(Element owner, List<PublicKey> keys) {
        var signatures = children(owner, DS, "Signature");
        if (signatures.isEmpty()) return false;
        require(signatures.size() == 1, INVALID_RESPONSE);
        var signature = signatures.getFirst();
        require(signature.getElementsByTagNameNS(DS, "Object").getLength() == 0
                && signature.getElementsByTagNameNS(DS, "RetrievalMethod").getLength() == 0, INVALID_RESPONSE);
        var info = one(signature, DS, "SignedInfo", INVALID_RESPONSE);
        require(CANONICALIZATION.contains(one(info, DS, "CanonicalizationMethod", INVALID_RESPONSE).getAttribute("Algorithm"))
                && SIGNATURE_METHODS.contains(one(info, DS, "SignatureMethod", INVALID_RESPONSE).getAttribute("Algorithm")), INVALID_RESPONSE);
        var ref = one(info, DS, "Reference", INVALID_RESPONSE);
        require(("#" + owner.getAttribute("ID")).equals(ref.getAttribute("URI"))
                && DIGEST_METHODS.contains(one(ref, DS, "DigestMethod", INVALID_RESPONSE).getAttribute("Algorithm")), INVALID_RESPONSE);
        var transforms = children(one(ref, DS, "Transforms", INVALID_RESPONSE), DS, "Transform");
        require(!transforms.isEmpty() && transforms.size() <= 2 && Transform.ENVELOPED.equals(transforms.getFirst().getAttribute("Algorithm"))
                && (transforms.size() == 1 || CANONICALIZATION.contains(transforms.getLast().getAttribute("Algorithm"))), INVALID_RESPONSE);
        try {
            var covered = new HashSet<Node>();
            require(XMLSignatureUtil.validateSingleNode(signature, new HardcodedKeyLocator(keys), covered)
                    && covered.size() == 1 && covered.contains(owner), INVALID_RESPONSE);
            return true;
        } catch (MarshalException | XMLSignatureException invalid) {
            throw new SamlProtocolException(INVALID_RESPONSE);
        }
    }

    private static void checkConditions(Element conditions, String entityId, Instant now) {
        Instant end = time(conditions, "NotOnOrAfter", INVALID_RESPONSE);
        require(end.isAfter(now.minusSeconds(SKEW_SECONDS)), INVALID_RESPONSE);
        if (conditions.hasAttribute("NotBefore")) {
            Instant start = time(conditions, "NotBefore", INVALID_RESPONSE);
            require(start.isBefore(end) && !start.isAfter(now.plusSeconds(SKEW_SECONDS)), INVALID_RESPONSE);
        }
        var restrictions = children(conditions, ASSERTION, "AudienceRestriction");
        require(!restrictions.isEmpty(), INVALID_RESPONSE);
        for (Node child = conditions.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) {
                require(is(element, ASSERTION, "AudienceRestriction") || is(element, ASSERTION, "OneTimeUse"), INVALID_RESPONSE);
            }
        }
        for (var restriction : restrictions) {
            require(children(restriction, ASSERTION, "Audience").stream()
                    .anyMatch(audience -> entityId.equals(text(audience, INVALID_RESPONSE))), INVALID_RESPONSE);
        }
    }

    private static void unexpired(Element element, String attribute, Instant now) {
        require(time(element, attribute, INVALID_RESPONSE).isAfter(now.minusSeconds(SKEW_SECONDS)), INVALID_RESPONSE);
    }
}
