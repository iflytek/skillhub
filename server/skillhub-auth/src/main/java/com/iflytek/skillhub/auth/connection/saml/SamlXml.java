package com.iflytek.skillhub.auth.connection.saml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

final class SamlXml {
    static final String PROTOCOL = "urn:oasis:names:tc:SAML:2.0:protocol";
    static final String ASSERTION = "urn:oasis:names:tc:SAML:2.0:assertion";
    static final String METADATA = "urn:oasis:names:tc:SAML:2.0:metadata";
    static final String DS = XMLSignature.XMLNS;
    static final String POST = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-POST";
    static final String REDIRECT = "urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect";
    static final int MAX_BYTES = 256 * 1024;

    private SamlXml() {}

    static Element parse(byte[] xml, SamlProtocolException.Reason reason) {
        require(xml.length > 0 && xml.length <= MAX_BYTES, reason);
        try {
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", "48");
            factory.setAttribute("jdk.xml.elementAttributeLimit", "48");
            factory.setAttribute("jdk.xml.maxXMLNameLimit", "256");
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            var doc = parser.parse(new ByteArrayInputStream(xml));
            require(doc.getElementsByTagName("*").getLength() <= 4096, reason);
            return doc.getDocumentElement();
        } catch (SAXException | IOException malformed) {
            throw new SamlProtocolException(reason);
        } catch (ParserConfigurationException unavailable) {
            throw new IllegalStateException("Secure SAML XML parser unavailable", unavailable);
        }
    }

    static boolean is(Element element, String namespace, String name) {
        return namespace.equals(element.getNamespaceURI()) && name.equals(element.getLocalName());
    }

    static List<Element> children(Element parent, String namespace, String name) {
        List<Element> matches = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && is(element, namespace, name)) matches.add(element);
        }
        return matches;
    }

    static Element one(Element parent, String namespace, String name, SamlProtocolException.Reason reason) {
        var matches = children(parent, namespace, name);
        require(matches.size() == 1, reason);
        return matches.getFirst();
    }

    static String text(Element element, SamlProtocolException.Reason reason) {
        // Comments and processing instructions are excluded by some canonicalization methods.
        // Accept only complete character data for every value used outside XML validation.
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            require(node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE, reason);
        }
        return element.getTextContent();
    }

    static Instant time(Element element, String attribute, SamlProtocolException.Reason reason) {
        try {
            return Instant.parse(element.getAttribute(attribute));
        } catch (DateTimeParseException invalid) {
            throw new SamlProtocolException(reason);
        }
    }

    static void require(boolean condition, SamlProtocolException.Reason reason) {
        if (!condition) throw new SamlProtocolException(reason);
    }
}
