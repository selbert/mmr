package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * XXE-hardened XML DOM parsing, local-name traversal, and pretty-printed UTF-8 serialization utilities.
 *
 * <p>Parsing first runs a streaming (StAX) pre-scan enforcing the structural
 * {@link XmlLimits} — maximum element depth, element count, and text-node
 * length — aborting as soon as a limit is exceeded, before any DOM tree is
 * built. Over-limit input fails closed with HTTP 422
 * {@code XML_LIMIT_EXCEEDED} instead of exhausting memory or stack. The
 * pre-scan is iterative, so deeply nested input cannot overflow the stack.
 * DOCTYPE declarations are rejected outright, as they already were by the
 * DOM parser configuration.
 */
public final class XmlHelper {

    private XmlHelper() {
    }

    /**
     * Quick heuristic check whether raw bytes look like XML before invoking the DOM parser.
     */
    public static boolean looksLikeXml(byte[] content) {
        if (content == null || content.length < 3) {
            return false;
        }
        int i = 0;
        // Skip UTF-8 BOM if present
        if (content.length >= 3
                && (content[0] & 0xFF) == 0xEF
                && (content[1] & 0xFF) == 0xBB
                && (content[2] & 0xFF) == 0xBF) {
            i = 3;
        }
        while (i < content.length && Character.isWhitespace(content[i])) {
            i++;
        }
        return i < content.length && content[i] == '<';
    }

    /**
     * Detection-friendly parse: returns empty for non-XML or malformed
     * input, but security and structural-limit rejections propagate as
     * {@link ConversionException} (422 {@code XML_LIMIT_EXCEEDED} /
     * {@code XML_DOCTYPE_NOT_ALLOWED}) so auto-detection surfaces them
     * instead of reporting the payload as merely unrecognized.
     */
    public static Optional<Document> tryParse(byte[] xmlBytes) {
        if (!looksLikeXml(xmlBytes)) {
            return Optional.empty();
        }
        try {
            return Optional.of(parse(xmlBytes));
        } catch (ConversionException e) {
            throw e;
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public static Document parse(byte[] xmlBytes) {
        return parse(xmlBytes, XmlLimits.fromConfig());
    }

    /**
     * Parses XML into a DOM document after enforcing the given structural
     * limits. Over-limit input throws {@link ConversionException} with HTTP
     * 422 {@code XML_LIMIT_EXCEEDED} and DOCTYPE-bearing input (XXE) with
     * 422 {@code XML_DOCTYPE_NOT_ALLOWED}; merely malformed input throws
     * {@link IllegalArgumentException}, as before.
     */
    public static Document parse(byte[] xmlBytes, XmlLimits limits) {
        enforceLimits(xmlBytes, limits);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
                @Override
                public void warning(org.xml.sax.SAXParseException e) {
                    // Ignore non-fatal XML warnings during detection/parsing
                }

                @Override
                public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
                    throw e;
                }

                @Override
                public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
                    throw e;
                }
            });
            return builder.parse(new ByteArrayInputStream(xmlBytes));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid XML payload: " + e.getMessage(), e);
        }
    }

    /**
     * Streaming structural pre-scan: counts element depth, total elements,
     * and text-node length, aborting the moment a limit is exceeded so a
     * hostile document is rejected after reading only a prefix of it.
     * Attribute values are held to the same length limit as text nodes.
     *
     * @throws ConversionException    HTTP 422 {@code XML_LIMIT_EXCEEDED} when a limit is
     *                                exceeded, 422 {@code XML_DOCTYPE_NOT_ALLOWED} on DOCTYPE
     * @throws IllegalArgumentException when the input is not well-formed XML
     */
    public static void enforceLimits(byte[] xmlBytes, XmlLimits limits) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        // Permissive about namespaces: the DOM parser below stays the
        // authority on well-formedness, this scan only bounds structure.
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, false);
        try {
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (IllegalArgumentException ignored) {
            // Some JAXP implementations do not support these properties
        }

        XMLStreamReader reader = null;
        try {
            reader = factory.createXMLStreamReader(new ByteArrayInputStream(xmlBytes));
            int depth = 0;
            long elements = 0;
            long textRun = 0;
            while (reader.hasNext()) {
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        depth++;
                        elements++;
                        textRun = 0;
                        if (depth > limits.maxDepth()) {
                            throw limitExceeded("element depth", limits.maxDepth(), "app.xml.max-depth");
                        }
                        if (elements > limits.maxElements()) {
                            throw limitExceeded("element count", limits.maxElements(), "app.xml.max-elements");
                        }
                        for (int i = 0; i < reader.getAttributeCount(); i++) {
                            String value = reader.getAttributeValue(i);
                            if (value != null && value.length() > limits.maxTextLength()) {
                                throw limitExceeded("attribute value length",
                                        limits.maxTextLength(), "app.xml.max-text-length");
                            }
                        }
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        depth--;
                        textRun = 0;
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA,
                            XMLStreamConstants.SPACE -> {
                        // Character data may arrive in chunks; bound the
                        // whole run between two tags, not each chunk.
                        textRun += reader.getTextLength();
                        if (textRun > limits.maxTextLength()) {
                            throw limitExceeded("text node length",
                                    limits.maxTextLength(), "app.xml.max-text-length");
                        }
                    }
                    case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
                            throw new ConversionException(422, "XML_DOCTYPE_NOT_ALLOWED",
                                    "DOCTYPE declarations are not allowed in XML payloads");
                    default -> {
                        // Start/end document, comments, processing
                        // instructions: nothing structural to bound.
                    }
                }
            }
        } catch (ConversionException | IllegalArgumentException e) {
            throw e;
        } catch (XMLStreamException e) {
            throw new IllegalArgumentException("Invalid XML payload: " + e.getMessage(), e);
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // Nothing to release beyond the in-memory stream
                }
            }
        }
    }

    private static ConversionException limitExceeded(String what, int limit, String configKey) {
        return new ConversionException(422, "XML_LIMIT_EXCEEDED",
                "XML " + what + " exceeds the maximum allowed value of " + limit
                        + " (" + configKey + ")");
    }

    public static Document newDocument() {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            return factory.newDocumentBuilder().newDocument();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot create XML document", e);
        }
    }

    public static byte[] toPrettyXmlBytes(Document doc) {
        try {
            TransformerFactory tf = TransformerFactory.newInstance();
            tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            try {
                tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                tf.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            } catch (IllegalArgumentException ignored) {
                // Some JAXP implementations do not support these attributes
            }
            Transformer transformer = tf.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, StandardCharsets.UTF_8.name());
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(doc), new StreamResult(baos));
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize XML document", e);
        }
    }

    public static String localName(Node node) {
        if (node == null) {
            return "";
        }
        String local = node.getLocalName();
        return local != null ? local : node.getNodeName();
    }

    public static Element firstChild(Element parent, String localName) {
        if (parent == null) {
            return null;
        }
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && localName.equals(localName(el))) {
                return el;
            }
        }
        return null;
    }

    public static List<Element> children(Element parent, String localName) {
        List<Element> result = new ArrayList<>();
        if (parent == null) {
            return result;
        }
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && localName.equals(localName(el))) {
                result.add(el);
            }
        }
        return result;
    }

    public static Element path(Element start, String... localNames) {
        Element current = start;
        for (String name : localNames) {
            if (current == null) {
                return null;
            }
            current = firstChild(current, name);
        }
        return current;
    }

    public static String text(Element parent, String... path) {
        Element target = path.length == 0 ? parent : path(parent, path);
        if (target == null) {
            return null;
        }
        String val = target.getTextContent();
        return val == null || val.isBlank() ? null : val.trim();
    }

    public static String attr(Element el, String attrName) {
        if (el == null || !el.hasAttribute(attrName)) {
            return null;
        }
        String v = el.getAttribute(attrName);
        return v == null || v.isBlank() ? null : v.trim();
    }

    public static Element append(Document doc, Element parent, String tagName, String textValue) {
        if (textValue == null || textValue.isBlank()) {
            return null;
        }
        Element el = doc.createElement(tagName);
        el.setTextContent(textValue.trim());
        parent.appendChild(el);
        return el;
    }

    public static Element appendNS(Document doc, Element parent, String namespaceUri, String qualifiedName, String textValue) {
        if (textValue == null || textValue.isBlank()) {
            return null;
        }
        Element el = doc.createElementNS(namespaceUri, qualifiedName);
        el.setTextContent(textValue.trim());
        parent.appendChild(el);
        return el;
    }

    public static Element appendEmpty(Document doc, Element parent, String tagName) {
        Element el = doc.createElement(tagName);
        parent.appendChild(el);
        return el;
    }

    public static Element appendEmptyNS(Document doc, Element parent, String namespaceUri, String qualifiedName) {
        Element el = doc.createElementNS(namespaceUri, qualifiedName);
        parent.appendChild(el);
        return el;
    }
}
