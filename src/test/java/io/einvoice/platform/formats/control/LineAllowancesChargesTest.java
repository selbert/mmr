package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.SerializeResult;
import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Line-level allowances/charges (EN 16931 BG-27/BG-28) must round-trip in
 * UBL, ZUGFeRD/CII and UN/EDIFACT (ALC segments) instead of being silently
 * dropped on parse and warned as unsupported on serialize. Targets that
 * cannot carry them (Yellowbill 2, SAP, Swiss QR-bill) must emit
 * LOSS_LINE_ALLOWANCES_CHARGES.
 */
class LineAllowancesChargesTest {

    private final UblInvoiceCodec ubl = new UblInvoiceCodec();
    private final ZugferdCiiCodec cii = new ZugferdCiiCodec();

    @Test
    void ublLineAllowanceAndChargeRoundTrip() {
        SerializeResult out = ubl.serialize(invoiceWithLineAllowances());
        String xml = new String(out.content(), StandardCharsets.UTF_8);
        assertTrue(xml.contains("<cac:AllowanceCharge>"), xml);
        assertNoLineLossWarning(out);

        CanonicalInvoice reparsed = ubl.parse(out.content(), DocumentType.INVOICE).document();
        assertLineAllowances(reparsed);
        // Document-level allowances stay empty: line detail is not promoted.
        assertTrue(reparsed.allowancesCharges().isEmpty());
    }

    @Test
    void ciiLineAllowanceAndChargeRoundTrip() {
        SerializeResult out = cii.serialize(invoiceWithLineAllowances());
        String xml = new String(out.content(), StandardCharsets.UTF_8);
        assertTrue(xml.contains("<ram:SpecifiedTradeAllowanceCharge>"), xml);
        assertNoLineLossWarning(out);

        CanonicalInvoice reparsed = cii.parse(out.content(), DocumentType.INVOICE).document();
        assertLineAllowances(reparsed);
        assertTrue(reparsed.allowancesCharges().isEmpty());
    }

    @Test
    void lineAllowancesSurviveUblToCiiConversion() {
        CanonicalInvoice fromUbl = ubl.parse(
                ubl.serialize(invoiceWithLineAllowances()).content(), DocumentType.INVOICE).document();
        CanonicalInvoice fromCii = cii.parse(
                cii.serialize(fromUbl).content(), DocumentType.INVOICE).document();
        assertLineAllowances(fromCii);
    }

    @Test
    void edifactLineAllowanceAndChargeRoundTrip() {
        UnEdifactInvoicCodec edifact = new UnEdifactInvoicCodec();
        SerializeResult out = edifact.serialize(invoiceWithLineAllowances());
        String edi = new String(out.content(), StandardCharsets.UTF_8);
        assertTrue(edi.contains("ALC+A"), edi);
        assertTrue(edi.contains("ALC+C"), edi);
        assertNoLineLossWarning(out);

        CanonicalInvoice reparsed = edifact.parse(out.content(), DocumentType.INVOICE).document();
        assertEquals(1, reparsed.lineItems().size());
        List<AllowanceCharge> acs = reparsed.lineItems().getFirst().allowancesCharges();
        assertEquals(2, acs.size());
        assertFalse(acs.get(0).chargeIndicator());
        assertEquals("95", acs.get(0).reasonCode());
        assertAmount("20.00", acs.get(0).amount());
        assertAmount("10.00", acs.get(0).multiplierPercent());
        assertTrue(acs.get(1).chargeIndicator());
        assertAmount("5.00", acs.get(1).amount());
        // Document-level allowances stay empty: line detail is not promoted.
        assertTrue(reparsed.allowancesCharges().isEmpty());
    }

    @Test
    void unsupportedTargetsWarnAboutLineAllowances() {
        CanonicalInvoice invoice = invoiceWithLineAllowances();
        assertLineLossWarning(new Yellowbill2Codec().serialize(invoice));
        assertLineLossWarning(new SapIdocInvoicCodec().serialize(invoice));
    }

    private static void assertLineAllowances(CanonicalInvoice invoice) {
        assertEquals(1, invoice.lineItems().size());
        List<AllowanceCharge> acs = invoice.lineItems().getFirst().allowancesCharges();
        assertEquals(2, acs.size());

        AllowanceCharge discount = acs.get(0);
        assertFalse(discount.chargeIndicator());
        assertEquals("Line discount", discount.reason());
        assertEquals("95", discount.reasonCode());
        assertAmount("20.00", discount.amount());
        assertAmount("200.00", discount.baseAmount());
        assertAmount("10.00", discount.multiplierPercent());

        AllowanceCharge surcharge = acs.get(1);
        assertTrue(surcharge.chargeIndicator());
        assertEquals("Handling", surcharge.reason());
        assertAmount("5.00", surcharge.amount());
    }

    private static void assertNoLineLossWarning(SerializeResult out) {
        assertTrue(out.diagnostics().stream()
                        .noneMatch(d -> "LOSS_LINE_ALLOWANCES_CHARGES".equals(d.code())),
                () -> "unexpected line-allowance loss warning: " + out.diagnostics());
    }

    private static void assertLineLossWarning(SerializeResult out) {
        assertTrue(out.diagnostics().stream()
                        .anyMatch(d -> "LOSS_LINE_ALLOWANCES_CHARGES".equals(d.code())),
                () -> "expected LOSS_LINE_ALLOWANCES_CHARGES in " + out.diagnostics());
    }

    private static CanonicalInvoice invoiceWithLineAllowances() {
        return CanonicalInvoice.builder()
                .documentNumber("INV-LINE-AC-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("185.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"),
                        List.of(
                                new AllowanceCharge(false, "Line discount", "95",
                                        new BigDecimal("20.00"), new BigDecimal("200.00"),
                                        new BigDecimal("10.00"), TaxCategory.STANDARD,
                                        new BigDecimal("8.10")),
                                new AllowanceCharge(true, "Handling", null,
                                        new BigDecimal("5.00"), null, null,
                                        TaxCategory.STANDARD, new BigDecimal("8.10"))),
                        null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("185.00"), new BigDecimal("14.99"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("185.00"), null, null,
                        new BigDecimal("185.00"), new BigDecimal("14.99"),
                        new BigDecimal("199.99"), null, null, new BigDecimal("199.99")))
                .build();
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }
}
