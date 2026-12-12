package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.DocumentType;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * External-oracle validation of codec output, breaking the self-referential
 * round-trip loop (own parser reading own serializer):
 *
 * <ul>
 *   <li>UBL Invoice/CreditNote/Order: validated against the official OASIS
 *       UBL 2.1 XSDs vendored under {@code schemas/ubl-2.1} (see the
 *       provenance README there).</li>
 *   <li>ZUGFeRD/CII: the UN/CEFACT CII XSD could not be obtained from an
 *       official source in this environment, so strict structural assertions
 *       (root/namespace, element order, mandatory EN 16931 elements) are used
 *       instead. This is weaker than XSD validation and is declared as such.</li>
 *   <li>Swiss QR-bill: SPC structural validation (31 lines, header, IBAN
 *       Mod-97, address type, amount/currency, reference type + checksum,
 *       EPD trailer).</li>
 *   <li>Golden files for serialized UBL/CII/QR output catch unintended
 *       wire-format drift; they enshrine current output and are NOT proof of
 *       counterparty validity on their own.</li>
 * </ul>
 */
class SchemaValidationTest {

    // ---------- UBL XSD validation ----------

    @Test
    void ublInvoiceSampleAndSerializedOutputValidateAgainstOasisXsd() throws Exception {
        assertXsdValid("UBL-Invoice-2.1.xsd", sample("sample-ubl-21.xml"));
        assertXsdValid("UBL-Invoice-2.1.xsd", sample("sample-ubl-multivat-special-chars.xml"));

        UblInvoiceCodec codec = new UblInvoiceCodec();
        BusinessDocument doc = codec.parse(sample("sample-ubl-21.xml"), DocumentType.INVOICE).document();
        assertXsdValid("UBL-Invoice-2.1.xsd", codec.serialize(doc).content());

        BusinessDocument multiVat = codec.parse(sample("sample-ubl-multivat-special-chars.xml"),
                DocumentType.INVOICE).document();
        assertXsdValid("UBL-Invoice-2.1.xsd", codec.serialize(multiVat).content());
    }

    @Test
    void ublCreditNoteSampleAndSerializedOutputValidateAgainstOasisXsd() throws Exception {
        assertXsdValid("UBL-CreditNote-2.1.xsd", sample("sample-ubl-credit-note.xml"));

        UblInvoiceCodec codec = new UblInvoiceCodec();
        BusinessDocument doc = codec.parse(sample("sample-ubl-credit-note.xml"), DocumentType.INVOICE).document();
        assertXsdValid("UBL-CreditNote-2.1.xsd", codec.serialize(doc).content());
    }

    @Test
    void ublOrderSampleAndSerializedOutputValidateAgainstOasisXsd() throws Exception {
        assertXsdValid("UBL-Order-2.1.xsd", sample("sample-ubl-order.xml"));

        UblOrderCodec codec = new UblOrderCodec();
        BusinessDocument doc = codec.parse(sample("sample-ubl-order.xml"), DocumentType.ORDER).document();
        assertXsdValid("UBL-Order-2.1.xsd", codec.serialize(doc).content());
    }

    // ---------- CII structural validation (no official XSD available) ----------

    @Test
    void ciiSampleAndSerializedOutputMatchEn16931Structure() throws Exception {
        assertCiiStructure(sample("sample-zugferd-cii.xml"));

        ZugferdCiiCodec codec = new ZugferdCiiCodec();
        BusinessDocument doc = codec.parse(sample("sample-zugferd-cii.xml"), DocumentType.INVOICE).document();
        assertCiiStructure(codec.serialize(doc).content());

        // Cross-format: UBL sample converted to CII must keep the structure.
        BusinessDocument ubl = new UblInvoiceCodec()
                .parse(sample("sample-ubl-21.xml"), DocumentType.INVOICE).document();
        assertCiiStructure(codec.serialize(ubl).content());
    }

    private void assertCiiStructure(byte[] xml) throws Exception {
        Document doc = parseXml(xml);
        Element root = doc.getDocumentElement();
        assertEquals("CrossIndustryInvoice", root.getLocalName());
        assertEquals("urn:un:unece:uncefact:data:standard:CrossIndustryInvoice:100",
                root.getNamespaceURI());

        List<String> topLevel = childLocalNames(root);
        assertEquals(List.of("ExchangedDocumentContext", "ExchangedDocument", "SupplyChainTradeTransaction"),
                topLevel, "CII top-level element order");

        Element exchanged = firstChild(root, "ExchangedDocument");
        assertNotNull(firstChild(exchanged, "ID"), "BT-1 invoice number");
        assertNotNull(firstChild(exchanged, "TypeCode"), "BT-3 invoice type code");
        Element issue = firstChild(exchanged, "IssueDateTime");
        assertNotNull(issue, "BT-2 issue date");
        Element dateString = firstChild(issue, "DateTimeString");
        assertNotNull(dateString);
        assertEquals("102", dateString.getAttribute("format"));
        assertTrue(dateString.getTextContent().trim().matches("\\d{8}"),
                "format 102 date must be YYYYMMDD: " + dateString.getTextContent());

        Element transaction = firstChild(root, "SupplyChainTradeTransaction");
        List<String> txChildren = childLocalNames(transaction);
        assertTrue(txChildren.contains("IncludedSupplyChainTradeLineItem"), "at least one line item");
        assertTrue(txChildren.indexOf("IncludedSupplyChainTradeLineItem")
                        < txChildren.indexOf("ApplicableHeaderTradeAgreement"),
                "line items precede header agreement");
        assertTrue(txChildren.indexOf("ApplicableHeaderTradeAgreement")
                        < txChildren.indexOf("ApplicableHeaderTradeDelivery"),
                "agreement precedes delivery");
        assertTrue(txChildren.indexOf("ApplicableHeaderTradeDelivery")
                        < txChildren.indexOf("ApplicableHeaderTradeSettlement"),
                "delivery precedes settlement");

        Element settlement = firstChild(transaction, "ApplicableHeaderTradeSettlement");
        assertNotNull(firstChild(settlement, "InvoiceCurrencyCode"), "BT-5 currency");
        Element summation = firstChild(settlement, "SpecifiedTradeSettlementHeaderMonetarySummation");
        assertNotNull(summation, "monetary summation");
        assertNotNull(firstChild(summation, "GrandTotalAmount"), "BT-112");
        assertNotNull(firstChild(summation, "DuePayableAmount"), "BT-115");
    }

    // ---------- Swiss QR-bill SPC structural validation ----------

    @Test
    void swissQrSampleAndSerializedOutputMatchSpcStructure() throws Exception {
        assertSpcStructure(new String(sample("sample-swiss-qr-bill.txt"), StandardCharsets.UTF_8));

        SwissQrBillCodec codec = new SwissQrBillCodec();
        BusinessDocument doc = codec.parse(sample("sample-swiss-qr-bill.txt"), DocumentType.INVOICE).document();
        assertSpcStructure(new String(codec.serialize(doc).content(), StandardCharsets.UTF_8));

        BusinessDocument ubl = new UblInvoiceCodec()
                .parse(sample("sample-ubl-21.xml"), DocumentType.INVOICE).document();
        assertSpcStructure(new String(codec.serialize(ubl).content(), StandardCharsets.UTF_8));
    }

    private void assertSpcStructure(String payload) {
        String[] lines = payload.replace("\r\n", "\n").split("\n", -1);
        // Trailing newline after the optional alternative-procedure line is allowed.
        int count = lines.length;
        while (count > 0 && lines[count - 1].isEmpty()) {
            count--;
        }
        assertTrue(count >= 31 && count <= 33,
                "SPC payload must have 31 lines plus up to 2 alternative-procedure lines, got " + count);
        assertEquals("SPC", lines[0], "QR type");
        assertEquals("0200", lines[1], "version");
        assertEquals("1", lines[2], "coding type UTF-8");

        String iban = lines[3].replace(" ", "");
        assertTrue(iban.matches("(CH|LI)\\d{19}"), "creditor IBAN must be CH/LI 21 chars: " + iban);
        assertTrue(mod97Valid(iban), "creditor IBAN Mod-97 check digit");

        assertAddressBlock(lines, 4, "creditor");
        // Lines 11-17: ultimate creditor, must be empty per current SPC spec.
        for (int i = 11; i <= 17; i++) {
            assertEquals("", lines[i], "ultimate creditor line " + (i + 1) + " must be empty");
        }

        if (!lines[18].isEmpty()) {
            assertTrue(Pattern.matches("\\d{1,9}\\.\\d{2}", lines[18]),
                    "amount format: " + lines[18]);
        }
        assertTrue(lines[19].equals("CHF") || lines[19].equals("EUR"),
                "currency must be CHF or EUR: " + lines[19]);

        if (!lines[20].isEmpty()) {
            assertAddressBlock(lines, 20, "debtor");
        }

        String referenceType = lines[27];
        String reference = lines[28];
        switch (referenceType) {
            case "QRR" -> {
                assertTrue(reference.matches("\\d{27}"), "QRR must be 27 digits");
                assertTrue(qrrCheckDigitValid(reference), "QRR Mod-10 recursive check digit");
                assertTrue(isQrIban(iban), "QRR requires a QR-IBAN");
            }
            case "SCOR" -> {
                assertTrue(reference.startsWith("RF"), "SCOR must start with RF");
                assertTrue(mod97Valid(reference), "SCOR Mod-97 check digits");
            }
            case "NON" -> assertEquals("", reference, "NON reference must be empty");
            default -> fail("reference type must be QRR/SCOR/NON: " + referenceType);
        }
        assertTrue(lines[29].length() <= 140, "unstructured message/billing info max 140 chars");
        assertEquals("EPD", lines[30], "trailer");
        for (int i = 31; i < count; i++) {
            assertTrue(lines[i].length() <= 140, "alternative procedure max 140 chars");
        }
    }

    private void assertAddressBlock(String[] lines, int start, String who) {
        String type = lines[start];
        assertTrue(type.equals("S") || type.equals("K"), who + " address type S/K: " + type);
        assertTrue(!lines[start + 1].isBlank() && lines[start + 1].length() <= 70,
                who + " name mandatory, max 70 chars");
        if (type.equals("S")) {
            assertTrue(lines[start + 6].matches("[A-Z]{2}"), who + " country code");
        }
    }

    private boolean isQrIban(String iban) {
        int iid = Integer.parseInt(iban.substring(4, 9));
        return iid >= 30000 && iid <= 31999;
    }

    private boolean mod97Valid(String value) {
        String rearranged = value.substring(4) + value.substring(0, 4);
        long remainder = 0;
        for (char c : rearranged.toCharArray()) {
            String digits = Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10);
            for (char d : digits.toCharArray()) {
                remainder = (remainder * 10 + (d - '0')) % 97;
            }
        }
        return remainder == 1;
    }

    private boolean qrrCheckDigitValid(String reference) {
        int[] table = {0, 9, 4, 6, 8, 2, 7, 1, 3, 5};
        int carry = 0;
        for (int i = 0; i < 26; i++) {
            carry = table[(carry + (reference.charAt(i) - '0')) % 10];
        }
        return (10 - carry) % 10 == reference.charAt(26) - '0';
    }

    // ---------- Golden files ----------

    @Test
    void serializedUblInvoiceMatchesGoldenFile() throws Exception {
        BusinessDocument doc = new UblInvoiceCodec()
                .parse(sample("sample-ubl-21.xml"), DocumentType.INVOICE).document();
        assertGolden("golden-ubl-invoice.xml", new UblInvoiceCodec().serialize(doc).content());
    }

    @Test
    void serializedCiiMatchesGoldenFile() throws Exception {
        BusinessDocument doc = new ZugferdCiiCodec()
                .parse(sample("sample-zugferd-cii.xml"), DocumentType.INVOICE).document();
        assertGolden("golden-cii.xml", new ZugferdCiiCodec().serialize(doc).content());
    }

    @Test
    void serializedSwissQrMatchesGoldenFile() throws Exception {
        BusinessDocument doc = new SwissQrBillCodec()
                .parse(sample("sample-swiss-qr-bill.txt"), DocumentType.INVOICE).document();
        assertGolden("golden-swiss-qr.txt", new SwissQrBillCodec().serialize(doc).content());
    }

    private void assertGolden(String name, byte[] actual) throws IOException {
        String expected = new String(sample("golden/" + name), StandardCharsets.UTF_8);
        assertEquals(normalize(expected), normalize(new String(actual, StandardCharsets.UTF_8)),
                "serialized output drifted from golden file " + name
                        + " (regenerate deliberately if the wire change is intended)");
    }

    private String normalize(String text) {
        return text.replace("\r\n", "\n").strip();
    }

    // ---------- helpers ----------

    private void assertXsdValid(String mainDocXsd, byte[] xml) throws Exception {
        URL xsdUrl = getClass().getResource("/schemas/ubl-2.1/maindoc/" + mainDocXsd);
        assertNotNull(xsdUrl, "vendored XSD missing: " + mainDocXsd);
        SchemaFactory factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");
        Schema schema = factory.newSchema(xsdUrl);
        Validator validator = schema.newValidator();
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try {
            validator.validate(new StreamSource(new ByteArrayInputStream(xml)));
        } catch (SAXException e) {
            fail("XSD validation against " + mainDocXsd + " failed: " + e.getMessage()
                    + "\nDocument:\n" + new String(xml, StandardCharsets.UTF_8));
        }
    }

    private Document parseXml(byte[] xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    private List<String> childLocalNames(Element parent) {
        List<String> names = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el) {
                names.add(el.getLocalName());
            }
        }
        return names;
    }

    private Element firstChild(Element parent, String localName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && localName.equals(el.getLocalName())) {
                return el;
            }
        }
        return null;
    }

    private byte[] sample(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/samples/" + name)) {
            assertNotNull(in, "sample missing: " + name);
            return in.readAllBytes();
        }
    }

}
