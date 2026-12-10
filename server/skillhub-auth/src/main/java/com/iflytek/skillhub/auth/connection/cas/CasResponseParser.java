package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_3_0;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_RESPONSE;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_SUBJECT;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolClient.CasIdentity;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** Parses a single bounded direct CAS service response. */
final class CasResponseParser {
    private static final String CAS_NAMESPACE = "http://www.yale.edu/tp/cas";
    private static final int MAX_ATTRIBUTES = 128;
    private static final int MAX_ATTRIBUTE_VALUES = 32;
    private static final int MAX_ATTRIBUTE_LENGTH = 4096;
    private static final Pattern FAILURE_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final ObjectReader JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(24)
                    .maxStringLength(MAX_ATTRIBUTE_LENGTH).maxNumberLength(128).build())
            .build()).reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private CasResponseParser() {
    }

    static Result parse(CasConnectionConfiguration configuration, byte[] bytes) {
        try {
            String document = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (document.startsWith("\uFEFF")) {
                document = document.substring(1);
            }
            String content = document.stripLeading();
            if (content.startsWith("<")) {
                return parseXml(configuration, document);
            }
            if (configuration.version() == CAS_3_0 && content.startsWith("{")) {
                return parseJson(configuration, document);
            }
        } catch (IOException | ParserConfigurationException | SAXException exception) {
            throw invalidResponse();
        }
        throw invalidResponse();
    }

    private static Result parseJson(CasConnectionConfiguration configuration, String document) throws IOException {
        JsonNode root = JSON.readTree(document);
        JsonNode response = root.path("serviceResponse");
        if (!root.isObject() || root.size() != 1 || !response.isObject() || response.size() != 1) {
            throw invalidResponse();
        }
        if (response.has("authenticationFailure")) {
            JsonNode failure = response.get("authenticationFailure");
            if (!failure.isObject() || !failure.has("code") || failure.size() != (failure.has("description") ? 2 : 1)
                    || (failure.has("description") && !failure.get("description").isTextual())) {
                throw invalidResponse();
            }
            return rejection(failure.path("code").textValue());
        }
        JsonNode success = response.path("authenticationSuccess");
        if (!success.isObject() || !success.has("user") || success.size() != 1 + (success.has("attributes") ? 1 : 0)
                + (success.has("proxyGrantingTicket") ? 1 : 0)) {
            throw invalidResponse();
        }
        if (success.has("proxyGrantingTicket")) {
            requireIou(success.get("proxyGrantingTicket").textValue());
        }
        String principal = CasConnectionConfiguration.validateSubject(success.path("user").textValue());
        var identity = new IdentityAttributes(configuration.subjectAttribute());
        if (success.has("attributes")) {
            JsonNode attributes = success.get("attributes");
            if (!attributes.isObject() || attributes.size() > MAX_ATTRIBUTES) {
                throw invalidResponse();
            }
            attributes.fields().forEachRemaining(attribute -> readJsonAttribute(identity, attribute.getKey(), attribute.getValue()));
        }
        return new Success(identity.resolve(principal));
    }

    private static void readJsonAttribute(IdentityAttributes identity, String name, JsonNode values) {
        if (values.isArray()) {
            if (values.size() > MAX_ATTRIBUTE_VALUES) {
                throw invalidResponse();
            }
            values.forEach(value -> readJsonValue(identity, name, value));
        } else {
            readJsonValue(identity, name, values);
        }
    }

    private static void readJsonValue(IdentityAttributes identity, String name, JsonNode value) {
        if (!value.isTextual() && !value.isNumber() && !value.isBoolean()) {
            throw invalidResponse();
        }
        identity.add(name, value.textValue());
    }

    private static Result parseXml(CasConnectionConfiguration configuration, String document)
            throws ParserConfigurationException, SAXException, IOException {
        var builder = xmlFactory().newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler() {
            @Override
            public void error(SAXParseException exception) throws SAXException {
                throw exception;
            }

            @Override
            public void fatalError(SAXParseException exception) throws SAXException {
                throw exception;
            }
        });
        Element root = builder.parse(new InputSource(new StringReader(document))).getDocumentElement();
        if (!isCasElement(root, "serviceResponse")) {
            throw invalidResponse();
        }
        List<Element> branches = elements(root);
        if (branches.size() != 1) {
            throw invalidResponse();
        }
        Element branch = branches.getFirst();
        if (isCasElement(branch, "authenticationFailure")) {
            scalar(branch);
            return rejection(branch.getAttribute("code"));
        }
        if (!isCasElement(branch, "authenticationSuccess")) {
            throw invalidResponse();
        }
        return parseXmlSuccess(configuration, branch);
    }

    private static Success parseXmlSuccess(CasConnectionConfiguration configuration, Element success) {
        String principal = null;
        boolean attributesSeen = false;
        boolean iouSeen = false;
        var identity = new IdentityAttributes(configuration.subjectAttribute());
        for (Element field : elements(success)) {
            if (isCasElement(field, "user") && principal == null) {
                principal = scalar(field);
            } else if (isCasElement(field, "attributes") && !attributesSeen) {
                readXmlAttributes(identity, field);
                attributesSeen = true;
            } else if (isCasElement(field, "proxyGrantingTicket") && !iouSeen) {
                requireIou(scalar(field));
                iouSeen = true;
            } else {
                throw invalidResponse();
            }
        }
        return new Success(identity.resolve(CasConnectionConfiguration.validateSubject(principal)));
    }

    private static void readXmlAttributes(IdentityAttributes identity, Element attributes) {
        boolean namedAttributesSeen = false;
        for (Element attribute : elements(attributes)) {
            if (isCasElement(attribute, "userAttributes")) {
                if (namedAttributesSeen) {
                    throw invalidResponse();
                }
                namedAttributesSeen = true;
                for (Element named : elements(attribute)) {
                    if (!isCasElement(named, "attribute") || named.getAttribute("name").isEmpty()) {
                        throw invalidResponse();
                    }
                    identity.add(named.getAttribute("name"), scalar(named));
                }
            } else if (CAS_NAMESPACE.equals(attribute.getNamespaceURI())) {
                identity.add(attribute.getLocalName(), scalar(attribute));
            }
        }
    }

    private static DocumentBuilderFactory xmlFactory() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "24");
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/elementAttributeLimit", "32");
        return factory;
    }

    private static List<Element> elements(Element parent) {
        List<Element> elements = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element) {
                if (elements.size() == MAX_ATTRIBUTES) {
                    throw invalidResponse();
                }
                elements.add(element);
            } else if (isText(child) && !child.getNodeValue().isBlank()) {
                throw invalidResponse();
            }
        }
        return elements;
    }

    private static String scalar(Element element) {
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (!isText(child) && child.getNodeType() != Node.COMMENT_NODE) {
                throw invalidResponse();
            }
        }
        String value = element.getTextContent();
        if (value.length() > MAX_ATTRIBUTE_LENGTH) {
            throw invalidResponse();
        }
        return value;
    }

    private static boolean isText(Node node) {
        return node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE;
    }

    private static boolean isCasElement(Element element, String name) {
        return CAS_NAMESPACE.equals(element.getNamespaceURI()) && name.equals(element.getLocalName());
    }

    private static void requireIou(String value) {
        if (!CasProtocolClient.hasOpaqueTokenPrefix(value, "PGTIOU-")) {
            throw invalidResponse();
        }
    }

    private static Rejection rejection(String code) {
        if (code == null || !FAILURE_CODE.matcher(code).matches()) {
            throw invalidResponse();
        }
        return switch (code) {
            case "INVALID_REQUEST" -> Rejection.INVALID_REQUEST;
            case "INVALID_TICKET" -> Rejection.INVALID_TICKET;
            case "INVALID_SERVICE", "UNAUTHORIZED_SERVICE" -> Rejection.INVALID_SERVICE;
            case "INVALID_TICKET_SPEC", "UNAUTHORIZED_SERVICE_PROXY", "INVALID_PROXY_CALLBACK" -> Rejection.INVALID_PROXY;
            default -> Rejection.UNAVAILABLE;
        };
    }

    private static CasProtocolException invalidResponse() {
        return new CasProtocolException(INVALID_RESPONSE);
    }

    sealed interface Result permits Success, Rejection {
    }

    record Success(CasIdentity identity) implements Result {
    }

    enum Rejection implements Result {
        INVALID_REQUEST(INVALID_CONFIGURATION),
        INVALID_TICKET(Reason.INVALID_TICKET),
        INVALID_SERVICE(Reason.INVALID_SERVICE),
        INVALID_PROXY(INVALID_RESPONSE),
        UNAVAILABLE(Reason.UNAVAILABLE);

        private final Reason reason;

        Rejection(Reason reason) {
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }

    private static final class IdentityAttributes {
        private final String subjectName;
        private boolean subjectSeen;
        private String subject;
        private String email;

        private IdentityAttributes(String subjectName) {
            this.subjectName = subjectName;
        }

        private void add(String name, String value) {
            if (name.equals(subjectName)) {
                if (subjectSeen) {
                    throw new CasProtocolException(INVALID_SUBJECT);
                }
                subjectSeen = true;
                subject = CasConnectionConfiguration.validateSubject(value);
            }
            if ("email".equals(name) && value != null && !value.isBlank()) {
                if (value.length() > 320 || (email != null && !email.equals(value))
                        || value.codePoints().anyMatch(CasConnectionConfiguration::isInvalidIdentityCharacter)) {
                    throw invalidResponse();
                }
                email = value;
            }
        }

        private CasIdentity resolve(String principal) {
            if (subjectName != null && !subjectSeen) {
                throw new CasProtocolException(INVALID_SUBJECT);
            }
            return new CasIdentity(subjectName == null ? principal : subject, principal, email);
        }
    }
}
