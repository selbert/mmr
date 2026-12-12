package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structural XML limits (depth / element count / text length) enforced by a
 * streaming pre-scan in XmlHelper, plus XXE/DOCTYPE rejection. Plain unit
 * test, no Quarkus needed; small explicit limits keep the fixtures tiny.
 */
class XmlHelperTest {

    private static final XmlLimits SMALL = new XmlLimits(5, 10, 16);

    private static byte[] xml(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    private static String nested(int depth) {
        return "<a>".repeat(depth) + "x" + "</a>".repeat(depth);
    }

    @Test
    void rejectsDeeplyNestedXml() {
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(nested(20)), SMALL));
        assertEquals(422, ex.httpStatus());
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
        assertTrue(ex.getMessage().contains("depth"), ex.getMessage());
    }

    @Test
    void rejectsElementFlood() {
        String flood = "<root>" + "<item/>".repeat(100) + "</root>";
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(flood), SMALL));
        assertEquals(422, ex.httpStatus());
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
        assertTrue(ex.getMessage().contains("element count"), ex.getMessage());
    }

    @Test
    void rejectsOverlongTextNode() {
        String longText = "<root><note>" + "x".repeat(100) + "</note></root>";
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(longText), SMALL));
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
        assertTrue(ex.getMessage().contains("text node"), ex.getMessage());
    }

    @Test
    void rejectsOverlongAttributeValue() {
        String longAttr = "<root ref=\"" + "x".repeat(100) + "\"/>";
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(longAttr), SMALL));
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
        assertTrue(ex.getMessage().contains("attribute"), ex.getMessage());
    }

    @Test
    void acceptsDocumentExactlyAtTheLimits() {
        // Depth 5, elements 5, text 16: exactly at every limit.
        String atLimit = "<a><b><c><d><e>" + "x".repeat(16) + "</e></d></c></b></a>";
        Document doc = XmlHelper.parse(xml(atLimit), SMALL);
        assertEquals("a", doc.getDocumentElement().getNodeName());
    }

    @Test
    void defaultLimitsRejectNestingBombWithoutStackOverflow() {
        // 5,000 levels would overflow a recursive walk; the iterative
        // pre-scan aborts at the default depth limit of 100.
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(nested(5_000))));
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
    }

    @Test
    void tryParsePropagatesLimitRejectionForDetection() {
        // Detection relies on tryParse: over-limit input must surface as
        // 422 XML_LIMIT_EXCEEDED on the auto-detect path, not be swallowed
        // into a plain "no match" / UNRECOGNIZED_FORMAT.
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.tryParse(xml(nested(5_000))));
        assertEquals(422, ex.httpStatus());
        assertEquals("XML_LIMIT_EXCEEDED", ex.errorCode());
    }

    @Test
    void tryParseStillReturnsEmptyForMalformedXml() {
        assertTrue(XmlHelper.tryParse(xml("<root><unclosed>")).isEmpty());
        assertTrue(XmlHelper.tryParse(xml("not xml at all")).isEmpty());
    }

    @Test
    void normalSampleStillParsesWithDefaultLimits() throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/samples/sample-ubl-21.xml")) {
            assertNotNull(in, "Missing sample fixture");
            Document doc = XmlHelper.parse(in.readAllBytes());
            assertEquals("Invoice", XmlHelper.localName(doc.getDocumentElement()));
        }
    }

    @Test
    void sampleWithPredefinedEntitiesStillParses() throws IOException {
        // &amp; is a predefined entity, not a DOCTYPE entity: must keep working.
        try (InputStream in = getClass().getResourceAsStream(
                "/samples/sample-ubl-multivat-special-chars.xml")) {
            assertNotNull(in, "Missing sample fixture");
            Document doc = XmlHelper.parse(in.readAllBytes());
            assertEquals("Invoice", XmlHelper.localName(doc.getDocumentElement()));
        }
    }

    @Test
    void rejectsXxeDoctypePayload() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <Invoice><ID>&xxe;</ID></Invoice>
                """;
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(xxe)));
        assertEquals(422, ex.httpStatus());
        assertEquals("XML_DOCTYPE_NOT_ALLOWED", ex.errorCode());
        ConversionException detectEx = assertThrows(ConversionException.class,
                () -> XmlHelper.tryParse(xml(xxe)));
        assertEquals("XML_DOCTYPE_NOT_ALLOWED", detectEx.errorCode());
    }

    @Test
    void rejectsBillionLaughsEntityExpansion() {
        String laughs = """
                <?xml version="1.0"?>
                <!DOCTYPE lolz [
                  <!ENTITY lol "lollollollollollollollollollol">
                  <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
                  <!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">
                ]>
                <Invoice><ID>&lol3;</ID></Invoice>
                """;
        ConversionException ex = assertThrows(ConversionException.class,
                () -> XmlHelper.parse(xml(laughs)));
        assertEquals("XML_DOCTYPE_NOT_ALLOWED", ex.errorCode());
        assertThrows(ConversionException.class, () -> XmlHelper.tryParse(xml(laughs)));
    }

    @Test
    void malformedXmlStillThrowsIllegalArgument() {
        assertThrows(IllegalArgumentException.class,
                () -> XmlHelper.parse(xml("<root><unclosed>"), SMALL));
    }

    @Test
    void limitsMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new XmlLimits(0, 10, 10));
        assertThrows(IllegalArgumentException.class, () -> new XmlLimits(10, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> new XmlLimits(10, 10, 0));
    }
}
