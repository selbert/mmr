package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PostalAddress;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.formats.entity.FormatId;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plain-JUnit tests for the UBL 2.1 Order codec: detection, sample parsing,
 * serialize/parse round-trip, and cross-type rejection. No Quarkus needed.
 */
class UblOrderCodecTest {

    private final UblOrderCodec codec = new UblOrderCodec();

    @Test
    void detectsUblOrderSampleWithHighConfidence() throws IOException {
        byte[] raw = readSample("/samples/sample-ubl-order.xml");
        DetectionResult detected = codec.detect(raw, null);
        assertTrue(detected.matched());
        assertEquals(FormatId.UBL_ORDER, detected.formatId());
        assertEquals(DocumentType.ORDER, detected.documentType());
        assertTrue(detected.confidence() >= 0.95, "Expected >=0.95, got " + detected.confidence());
        assertEquals("2.1", detected.detectedVersion());
    }

    @Test
    void doesNotDetectUblInvoiceAsOrder() throws IOException {
        byte[] raw = readSample("/samples/sample-ubl-21.xml");
        assertFalse(codec.detect(raw, null).matched(), "An Invoice must not match the Order codec");
    }

    @Test
    void parsesSampleOrderWithAllFields() throws IOException {
        CanonicalOrder order = codec.parse(readSample("/samples/sample-ubl-order.xml"), DocumentType.ORDER).document();

        assertEquals("PO-2026-5501", order.documentNumber());
        assertEquals(LocalDate.of(2026, 11, 20), order.issueDate());
        assertEquals(LocalDate.of(2026, 12, 10), order.requestedDeliveryDate());
        assertEquals("CHF", order.currencyCode());
        assertEquals("PROC-77", order.buyerReference());
        assertEquals("CTR-2026-118", order.contractReference());
        assertEquals("Muster GmbH", order.buyer().name());
        assertEquals("CUST-CH-99", order.buyer().partyId());
        assertEquals("Alpine Cloud AG", order.seller().name());
        assertEquals("CHE-123.456.789 MWST", order.seller().vatId().orElse(null));
        assertEquals("Muster GmbH Warehouse", order.deliveryParty().name());
        assertEquals("Zurich", order.deliveryParty().address().city());
        assertEquals(1, order.notes().size());
        assertTrue(order.notes().getFirst().contains("dock 3"));

        assertNotNull(order.totals());
        assertEquals(0, new BigDecimal("5900.00").compareTo(order.totals().payableAmount()));
        assertEquals(0, new BigDecimal("5900.00").compareTo(order.totals().lineExtensionAmount()));

        assertEquals(2, order.lineItems().size());
        OrderLineItem first = order.lineItems().getFirst();
        assertEquals("1", first.id());
        assertEquals("Server Rack", first.name());
        assertEquals("42U server rack with power distribution", first.description());
        assertEquals(0, new BigDecimal("2").compareTo(first.quantity()));
        assertEquals("C62", first.unitCode());
        assertEquals(0, new BigDecimal("2500.00").compareTo(first.unitPrice()));
        assertEquals(0, new BigDecimal("5000.00").compareTo(first.lineExtensionAmount()));
        assertEquals("SKU-RACK-42", first.sellerItemId());
        assertEquals("7640123456789", first.standardItemId());
        assertEquals(LocalDate.of(2026, 12, 10), first.requestedDeliveryDate());

        OrderLineItem second = order.lineItems().get(1);
        assertEquals("2", second.id());
        assertEquals("Network Switch", second.name());
        assertEquals(0, new BigDecimal("5").compareTo(second.quantity()));
        assertEquals(0, new BigDecimal("180.00").compareTo(second.unitPrice()));
        assertEquals(0, new BigDecimal("900.00").compareTo(second.lineExtensionAmount()));
        assertNull(second.requestedDeliveryDate());
    }

    @Test
    void roundTripsOrderThroughSerializeAndParse() {
        CanonicalOrder original = new CanonicalOrder(
                "PO-2026-9001",
                LocalDate.of(2026, 11, 25),
                LocalDate.of(2026, 12, 20),
                "EUR",
                "BUYER-REF-1",
                "CTR-9",
                new Party("Buyer BV", null, "BUY-1", null, List.of(),
                        new PostalAddress("Keizersgracht 1", null, null, "1015", "Amsterdam", null, "NL"), null),
                new Party("Seller GmbH", null, "SEL-1", null, List.of(), null, null),
                new Party("Buyer BV Warehouse", null, null, null, List.of(),
                        new PostalAddress("Havenweg 3", null, null, "1015", "Amsterdam", null, "NL"), null),
                List.of(
                        new OrderLineItem("1", "Widget", "Blue widget", new BigDecimal("3"), "C62",
                                new BigDecimal("10.00"), new BigDecimal("30.00"), "W-1", "B-W-1", null,
                                LocalDate.of(2026, 12, 20)),
                        new OrderLineItem("2", "Gadget", null, new BigDecimal("1"), "C62",
                                new BigDecimal("99.50"), new BigDecimal("99.50"), null, null, null, null)
                ),
                null,
                List.of("Handle with care"),
                List.of()
        );

        byte[] xml = codec.serialize(original).content();
        String text = new String(xml, StandardCharsets.UTF_8);
        assertTrue(text.contains("<Order"), "Serialized output must use the UBL Order root element");
        assertTrue(text.contains("PO-2026-9001"));

        CanonicalOrder roundTripped = codec.parse(xml, DocumentType.ORDER).document();
        assertEquals("PO-2026-9001", roundTripped.documentNumber());
        assertEquals(LocalDate.of(2026, 11, 25), roundTripped.issueDate());
        assertEquals(LocalDate.of(2026, 12, 20), roundTripped.requestedDeliveryDate());
        assertEquals("EUR", roundTripped.currencyCode());
        assertEquals("BUYER-REF-1", roundTripped.buyerReference());
        assertEquals("CTR-9", roundTripped.contractReference());
        assertEquals("Buyer BV", roundTripped.buyer().name());
        assertEquals("Amsterdam", roundTripped.buyer().address().city());
        assertEquals("Seller GmbH", roundTripped.seller().name());
        assertEquals("Buyer BV Warehouse", roundTripped.deliveryParty().name());
        assertEquals(List.of("Handle with care"), roundTripped.notes());
        assertEquals(2, roundTripped.lineItems().size());
        assertEquals("Widget", roundTripped.lineItems().getFirst().name());
        assertEquals(0, new BigDecimal("3").compareTo(roundTripped.lineItems().getFirst().quantity()));
        assertEquals(0, new BigDecimal("10.00").compareTo(roundTripped.lineItems().getFirst().unitPrice()));
        assertEquals(LocalDate.of(2026, 12, 20), roundTripped.lineItems().getFirst().requestedDeliveryDate());
        assertEquals("Gadget", roundTripped.lineItems().get(1).name());
        // Totals are derived from the lines when the source order has none.
        assertEquals(0, new BigDecimal("129.50").compareTo(roundTripped.totals().payableAmount()));
        assertEquals(0, new BigDecimal("129.50").compareTo(roundTripped.totals().lineExtensionAmount()));
    }

    @Test
    void sampleOrderRoundTripsThroughSerializeAndParse() throws IOException {
        CanonicalOrder parsed = codec.parse(readSample("/samples/sample-ubl-order.xml"), DocumentType.ORDER).document();
        CanonicalOrder again = codec.parse(codec.serialize(parsed).content(), DocumentType.ORDER).document();
        assertEquals(parsed.documentNumber(), again.documentNumber());
        assertEquals(parsed.issueDate(), again.issueDate());
        assertEquals(parsed.requestedDeliveryDate(), again.requestedDeliveryDate());
        assertEquals(parsed.currencyCode(), again.currencyCode());
        assertEquals(parsed.buyer().name(), again.buyer().name());
        assertEquals(parsed.seller().name(), again.seller().name());
        assertEquals(parsed.lineItems().size(), again.lineItems().size());
        assertEquals(parsed.lineItems().getFirst().name(), again.lineItems().getFirst().name());
        assertEquals(0, parsed.totals().payableAmount().compareTo(again.totals().payableAmount()));
    }

    @Test
    void roundTripsTaxTotalAndAllowanceChargeTotals() {
        CanonicalOrder original = orderWithTotals(new MonetaryTotals(
                new BigDecimal("100.00"), new BigDecimal("5.00"), new BigDecimal("2.00"),
                new BigDecimal("97.00"), new BigDecimal("7.85"), new BigDecimal("104.85"),
                new BigDecimal("10.00"), new BigDecimal("0.15"), new BigDecimal("95.00")),
                List.of(new OrderLineItem("1", "Widget", null, new BigDecimal("1"), "C62",
                        new BigDecimal("100.00"), new BigDecimal("100.00"), null, null, null, null)));

        var serialized = codec.serialize(original);
        String xml = new String(serialized.content(), StandardCharsets.UTF_8);
        assertTrue(xml.contains("TaxTotal"), "Serialized order must carry cac:TaxTotal");
        assertTrue(serialized.diagnostics().isEmpty(),
                "Complete totals must not warn: " + serialized.diagnostics());

        CanonicalOrder again = codec.parse(serialized.content(), DocumentType.ORDER).document();
        assertEquals(0, new BigDecimal("7.85").compareTo(again.totals().taxTotalAmount()));
        assertEquals(0, new BigDecimal("5.00").compareTo(again.totals().allowanceTotalAmount()));
        assertEquals(0, new BigDecimal("2.00").compareTo(again.totals().chargeTotalAmount()));
        assertEquals(0, new BigDecimal("10.00").compareTo(again.totals().prepaidAmount()));
        assertEquals(0, new BigDecimal("0.15").compareTo(again.totals().roundingAmount()));
        assertEquals(0, new BigDecimal("95.00").compareTo(again.totals().payableAmount()));
    }

    @Test
    void missingValuesWarnOnParseAndSerializeInsteadOfSilentZero() {
        String xml = """
                <Order xmlns="urn:oasis:names:specification:ubl:schema:xsd:Order-2"
                       xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
                       xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
                  <cbc:ID>PO-MISSING-1</cbc:ID>
                  <cac:OrderLine><cac:LineItem>
                    <cac:Item><cbc:Name>Widget</cbc:Name></cac:Item>
                  </cac:LineItem></cac:OrderLine>
                </Order>
                """;
        var parsed = codec.parse(xml.getBytes(StandardCharsets.UTF_8), DocumentType.ORDER);
        assertTrue(parsed.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("MISSING_NUMERIC_VALUE")
                                && d.fieldPath().equals("lineItems[0].unitPrice")),
                "Parse must warn on missing unit price: " + parsed.diagnostics());
        assertTrue(parsed.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("MISSING_NUMERIC_VALUE")
                                && d.fieldPath().equals("totals.payableAmount")),
                "Parse must warn on missing payable amount: " + parsed.diagnostics());
        assertNull(parsed.document().lineItems().getFirst().unitPrice(),
                "Missing price stays null, never 0.00");

        var serialized = codec.serialize(parsed.document());
        assertTrue(serialized.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("MISSING_VALUE_DEFAULTED")
                                && d.fieldPath().equals("lineItems[0].unitPrice")),
                "Serialize must warn on defaulted unit price: " + serialized.diagnostics());
        assertTrue(serialized.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("MISSING_VALUE_DEFAULTED")
                                && d.fieldPath().equals("totals.payableAmount")),
                "Serialize must warn on derived payable amount: " + serialized.diagnostics());
    }

    @Test
    void missingLineIdsGetUniqueFallbacksWithoutColliding() {
        CanonicalOrder original = orderWithTotals(null, List.of(
                new OrderLineItem(null, "A", null, new BigDecimal("1"), "C62",
                        new BigDecimal("1.00"), new BigDecimal("1.00"), null, null, null, null),
                new OrderLineItem("1", "B", null, new BigDecimal("1"), "C62",
                        new BigDecimal("2.00"), new BigDecimal("2.00"), null, null, null, null),
                new OrderLineItem(null, "C", null, new BigDecimal("1"), "C62",
                        new BigDecimal("3.00"), new BigDecimal("3.00"), null, null, null, null)));

        var serialized = codec.serialize(original);
        CanonicalOrder again = codec.parse(serialized.content(), DocumentType.ORDER).document();
        List<String> ids = again.lineItems().stream().map(OrderLineItem::id).toList();
        assertEquals(3, new java.util.HashSet<>(ids).size(), "Line ids must be unique: " + ids);
        assertEquals("1", ids.get(1), "Existing id is preserved");
        assertEquals(2, serialized.diagnostics().stream()
                        .filter(d -> d.code().equals("MISSING_VALUE_DEFAULTED") && d.fieldPath().endsWith(".id"))
                        .count(),
                "Each fallback id must warn: " + serialized.diagnostics());
    }

    private CanonicalOrder orderWithTotals(MonetaryTotals totals, List<OrderLineItem> lines) {
        return new CanonicalOrder("PO-2026-9100", LocalDate.of(2026, 11, 25), null, "CHF",
                null, null,
                new Party("Buyer BV", null, null, null, List.of(), null, null),
                new Party("Seller GmbH", null, null, null, List.of(), null, null),
                null, lines, totals, List.of(), List.of());
    }

    @Test
    void rejectsNonOrderDocuments() throws IOException {
        byte[] invoice = readSample("/samples/sample-ubl-21.xml");
        assertThrows(IllegalArgumentException.class,
                () -> codec.parse(invoice, DocumentType.INVOICE));
        assertThrows(IllegalArgumentException.class,
                () -> codec.serialize(io.einvoice.platform.documents.entity.CanonicalInvoice.builder()
                        .documentNumber("INV-1").build()));
    }

    private byte[] readSample(String path) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(path)) {
            assertNotNull(is, "Missing sample fixture: " + path);
            return is.readAllBytes();
        }
    }
}
