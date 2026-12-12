package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.documents.entity.PaymentTerms;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.SerializeResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PaymentTerms handling must be consistent across codecs: net days are
 * derived from issue -> due date on parse wherever a due date is carried
 * (UBL, SAP, EDIFACT, Yellowbill 2/3, CII, Swiss QR-bill via Swico S1), and
 * a cash discount a format cannot express (EDIFACT, Yellowbill 2/3, CII)
 * must produce a LOSS_PAYMENT_TERMS_DISCOUNT warning instead of being
 * dropped silently. UBL/SAP express every field; Swiss QR-bill carries
 * discount + net days in Swico S1 field 40. Plain unit tests, no Quarkus.
 */
class PaymentTermsRoundTripTest {

    private final UblInvoiceCodec ubl = new UblInvoiceCodec();
    private final SapIdocInvoicCodec sap = new SapIdocInvoicCodec();
    private final UnEdifactInvoicCodec edifact = new UnEdifactInvoicCodec();
    private final Yellowbill2Codec yellowbill2 = new Yellowbill2Codec();
    private final Yellowbill3Codec yellowbill3 = new Yellowbill3Codec();
    private final ZugferdCiiCodec cii = new ZugferdCiiCodec();
    private final SwissQrBillCodec qrBill = new SwissQrBillCodec();

    private static CanonicalInvoice richInvoice() {
        return CanonicalInvoice.builder()
                .documentNumber("INV-2026-1001")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Alpine Cloud AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, null,
                        PaymentMeans.REF_TYPE_NON,
                        new BankAccount("CH9300762011623852957", "POFICHBEXXX", "Alpine Cloud AG", null), null))
                .paymentTerms(new PaymentTerms("Net 30 days", LocalDate.of(2026, 12, 15),
                        30, new BigDecimal("2.00"), 10))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("200.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("200.00"), new BigDecimal("16.20"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null, new BigDecimal("200.00"),
                        new BigDecimal("16.20"), new BigDecimal("216.20"), null, null, new BigDecimal("216.20")))
                .build();
    }

    @Test
    void ublRoundTripPreservesAllPaymentTermsFields() {
        CanonicalInvoice reparsed = roundTrip(ubl, richInvoice());
        assertTerms(reparsed.paymentTerms(), "Net 30 days",
                LocalDate.of(2026, 12, 15), 30, "2.00", 10);
    }

    @Test
    void sapIdocRoundTripPreservesAllPaymentTermsFields() {
        CanonicalInvoice reparsed = roundTrip(sap, richInvoice());
        assertTerms(reparsed.paymentTerms(), "Net 30 days",
                LocalDate.of(2026, 12, 15), 30, "2.00", 10);
    }

    @Test
    void edifactRoundTripPreservesDescriptionDueDateAndNetDaysAndWarnsAboutDiscount() {
        CanonicalInvoice invoice = richInvoice();
        SerializeResult serialized = edifact.serialize(invoice);
        String edi = new String(serialized.content(), StandardCharsets.UTF_8);
        assertTrue(edi.contains("PAT+1++Net 30 days"), "PAT segment should carry the description");
        assertTrue(edi.contains("DTM+13:20261215:102"), "DTM+13 should carry the due date");

        List<String> warningCodes = serialized.diagnostics().stream()
                .filter(d -> d.severity() == io.einvoice.platform.conversion.entity.DiagnosticSeverity.WARNING
                        && "LOSS_PAYMENT_TERMS_DISCOUNT".equals(d.code()))
                .map(ConversionDiagnostic::fieldPath)
                .toList();
        assertTrue(warningCodes.contains("paymentTerms.discountPercent"),
                "Discount percent loss must be warned, got: " + serialized.diagnostics());
        assertTrue(warningCodes.contains("paymentTerms.discountDays"),
                "Discount days loss must be warned, got: " + serialized.diagnostics());

        CanonicalInvoice reparsed = edifact.parse(serialized.content(), DocumentType.INVOICE).document();
        assertTerms(reparsed.paymentTerms(), "Net 30 days",
                LocalDate.of(2026, 12, 15), 30, null, null);
    }

    @Test
    void parsesPaymentTermsFromUblSample() throws IOException {
        CanonicalInvoice parsed = ubl.parse(readSample("/samples/sample-ubl-21.xml"), DocumentType.INVOICE).document();
        assertTerms(parsed.paymentTerms(), "Net 30 days",
                LocalDate.of(2026, 12, 15), 30, null, null);
    }

    @Test
    void parsesPaymentTermsFromSapIdocSample() throws IOException {
        CanonicalInvoice parsed = sap.parse(readSample("/samples/sample-sap-idoc.xml"), DocumentType.INVOICE).document();
        // Sample has E1EDK03/028 due date 2026-12-22 and issue date 2026-11-22, no E1EDK18:
        // net days are derived from issue -> due date.
        assertNotNull(parsed.paymentTerms());
        assertEquals(LocalDate.of(2026, 12, 22), parsed.paymentTerms().dueDate());
        assertEquals(30, parsed.paymentTerms().netDays());
        assertNull(parsed.paymentTerms().description());
        assertNull(parsed.paymentTerms().discountPercent());
        assertNull(parsed.paymentTerms().discountDays());
    }

    @Test
    void parsesPaymentTermsFromEdifactSample() throws IOException {
        CanonicalInvoice parsed = edifact.parse(readSample("/samples/sample-unedifact-invoic.edi"), DocumentType.INVOICE).document();
        assertTerms(parsed.paymentTerms(), "Net 30 days",
                LocalDate.of(2026, 12, 25), 30, null, null);
    }

    @Test
    void ublRoundTripPreservesNetDaysViaDueDateWhenOnlyNetDaysKnown() {
        CanonicalInvoice onlyNetDays = CanonicalInvoice.builder()
                .documentNumber("INV-2026-1002")
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Alpine Cloud AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .paymentTerms(new PaymentTerms(null, null, 30, null, null))
                .addLineItem(new LineItem("1", "Consulting", null, BigDecimal.ONE, "HUR",
                        new BigDecimal("200.00"), BigDecimal.ONE, new BigDecimal("200.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("200.00"), new BigDecimal("16.20"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null, new BigDecimal("200.00"),
                        new BigDecimal("16.20"), new BigDecimal("216.20"), null, null, new BigDecimal("216.20")))
                .build();

        CanonicalInvoice reparsed = roundTrip(ubl, onlyNetDays);
        assertNotNull(reparsed.paymentTerms());
        assertEquals(LocalDate.of(2026, 12, 15), reparsed.paymentTerms().dueDate());
        assertEquals(30, reparsed.paymentTerms().netDays());
    }


    @Test
    void yellowbill2RoundTripDerivesNetDaysAndWarnsAboutDiscount() {
        assertDueDateOnlyCodec(yellowbill2);
    }

    @Test
    void yellowbill3RoundTripDerivesNetDaysAndWarnsAboutDiscount() {
        assertDueDateOnlyCodec(yellowbill3);
    }

    @Test
    void ciiRoundTripDerivesNetDaysAndWarnsAboutDiscount() {
        assertDueDateOnlyCodec(cii);
    }

    /** Yellowbill 2/3 and CII carry description + due date only. */
    private void assertDueDateOnlyCodec(FormatCodec codec) {
        SerializeResult serialized = codec.serialize(richInvoice());
        List<String> warningPaths = serialized.diagnostics().stream()
                .filter(d -> d.severity() == DiagnosticSeverity.WARNING
                        && "LOSS_PAYMENT_TERMS_DISCOUNT".equals(d.code()))
                .map(ConversionDiagnostic::fieldPath)
                .toList();
        assertTrue(warningPaths.contains("paymentTerms.discountPercent"),
                "Discount percent loss must be warned, got: " + serialized.diagnostics());
        assertTrue(warningPaths.contains("paymentTerms.discountDays"),
                "Discount days loss must be warned, got: " + serialized.diagnostics());

        CanonicalInvoice reparsed = (CanonicalInvoice) codec.parse(serialized.content(), DocumentType.INVOICE).document();
        // Net days derived from issue date (2026-11-15) -> due date (2026-12-15).
        assertTerms(reparsed.paymentTerms(), "Net 30 days",
                LocalDate.of(2026, 12, 15), 30, null, null);
    }

    @Test
    void swissQrRoundTripPreservesNetDaysAndDiscountViaSwico() {
        SerializeResult serialized = qrBill.serialize(richInvoice());
        String payload = new String(serialized.content(), StandardCharsets.UTF_8);
        assertTrue(payload.contains("/40/2:10;0:30"),
                "Swico field 40 should carry discount and net days, got: " + payload);
        assertTrue(serialized.diagnostics().stream()
                        .noneMatch(d -> "LOSS_PAYMENT_TERMS_DISCOUNT".equals(d.code())),
                "Discount is carried by Swico, so no loss warning expected: " + serialized.diagnostics());

        CanonicalInvoice reparsed = qrBill.parse(serialized.content(), DocumentType.INVOICE).document();
        assertNotNull(reparsed.paymentTerms());
        assertEquals(30, reparsed.paymentTerms().netDays());
        assertEquals(LocalDate.of(2026, 12, 15), reparsed.paymentTerms().dueDate());
        assertEquals(0, new BigDecimal("2").compareTo(reparsed.paymentTerms().discountPercent()));
        assertEquals(10, reparsed.paymentTerms().discountDays());
    }

    @Test
    void swissQrUsesPaymentTermsDueDateWhenHeaderDueDateAbsent() {
        // richInvoice has no header dueDate, only paymentTerms.dueDate/netDays:
        // field 40 must still be written (previously only invoice.dueDate counted).
        CanonicalInvoice termsOnly = CanonicalInvoice.builder()
                .documentNumber("INV-2026-1003")
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Alpine Cloud AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, null,
                        PaymentMeans.REF_TYPE_NON,
                        new BankAccount("CH9300762011623852957", null, null, null), null))
                .paymentTerms(new PaymentTerms(null, LocalDate.of(2026, 12, 15), null, null, null))
                .totals(new MonetaryTotals(null, null, null, null, null, null, null, null, new BigDecimal("216.20")))
                .build();
        String payload = new String(qrBill.serialize(termsOnly).content(), StandardCharsets.UTF_8);
        assertTrue(payload.contains("/40/0:30"),
                "Net days should be derived from terms due date, got: " + payload);
    }

    @Test
    void swissQrWarnsWhenDueDateCannotBeCarried() {
        // Due date known but no issue date and no net days: Swico field 40
        // (net days) cannot represent it, so warn instead of dropping silently.
        CanonicalInvoice noIssue = CanonicalInvoice.builder()
                .documentNumber("INV-2026-1004")
                .currencyCode("CHF")
                .seller(new Party("Alpine Cloud AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, null,
                        PaymentMeans.REF_TYPE_NON,
                        new BankAccount("CH9300762011623852957", null, null, null), null))
                .paymentTerms(new PaymentTerms(null, LocalDate.of(2026, 12, 15), null, new BigDecimal("2.00"), 10))
                .totals(new MonetaryTotals(null, null, null, null, null, null, null, null, new BigDecimal("216.20")))
                .build();
        SerializeResult serialized = qrBill.serialize(noIssue);
        List<String> codes = serialized.diagnostics().stream().map(ConversionDiagnostic::code).toList();
        assertTrue(codes.contains("LOSS_PAYMENT_TERMS_DUE_DATE"),
                "Uncarriable due date must be warned, got: " + serialized.diagnostics());
        assertTrue(codes.contains("LOSS_PAYMENT_TERMS_DISCOUNT"),
                "Discount without net days must be warned, got: " + serialized.diagnostics());
    }

    private CanonicalInvoice roundTrip(io.einvoice.platform.formats.entity.FormatCodec codec, CanonicalInvoice invoice) {
        SerializeResult serialized = codec.serialize(invoice);
        return (CanonicalInvoice) codec.parse(serialized.content(), DocumentType.INVOICE).document();
    }

    private static void assertTerms(PaymentTerms terms, String description, LocalDate dueDate,
                                    Integer netDays, String discountPercent, Integer discountDays) {
        assertNotNull(terms, "Expected payment terms to be present");
        assertEquals(description, terms.description());
        assertEquals(dueDate, terms.dueDate());
        assertEquals(netDays, terms.netDays());
        if (discountPercent == null) {
            assertNull(terms.discountPercent(), "Expected no discount percent");
        } else {
            assertNotNull(terms.discountPercent());
            assertEquals(0, new BigDecimal(discountPercent).compareTo(terms.discountPercent()),
                    "Discount percent mismatch");
        }
        assertEquals(discountDays, terms.discountDays());
    }

    private static byte[] readSample(String path) throws IOException {
        try (InputStream is = PaymentTermsRoundTripTest.class.getResourceAsStream(path)) {
            assertNotNull(is, "Missing sample fixture: " + path);
            return is.readAllBytes();
        }
    }
}
