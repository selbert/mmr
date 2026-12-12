package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.documents.entity.PaymentTerms;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.formats.entity.FormatId;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostConversionAttributeVerifierTest {

    private final PostConversionAttributeVerifier verifier = new PostConversionAttributeVerifier();

    /** Codec stub whose re-parse returns a fixed document (or null / throws). */
    private static FormatCodec stubCodec(BusinessDocument reparsed) {
        return stubCodec(reparsed, List.of());
    }

    private static FormatCodec stubCodec(BusinessDocument reparsed, List<ConversionDiagnostic> parseDiagnostics) {
        return new FormatCodec() {
            @Override
            public FormatDescriptor descriptor() {
                return new FormatDescriptor(FormatId.UBL_21, "stub", "1", "stub", "application/xml",
                        List.of(), "xml", Set.of(DocumentType.INVOICE, DocumentType.ORDER),
                        Set.of(FormatCapability.LINE_ITEMS, FormatCapability.TAX_BREAKDOWN,
                                FormatCapability.BUYER_REFERENCE, FormatCapability.ORDER_REFERENCE,
                                FormatCapability.CREDIT_NOTE, FormatCapability.BANK_ACCOUNT,
                                FormatCapability.QR_REFERENCE, FormatCapability.PAYMENT_TERMS));
            }

            @Override
            public DetectionResult detect(byte[] rawContent, String fileNameHint) {
                return DetectionResult.noMatch(FormatId.UBL_21);
            }

            @Override
            public ParseResult<? extends BusinessDocument> parse(byte[] rawContent, DocumentType documentType) {
                return new ParseResult<>(reparsed, null, parseDiagnostics);
            }

            @Override
            public SerializeResult serialize(BusinessDocument document) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static Party party(String name) {
        return new Party(name, null, null, null, List.of(), null, null);
    }

    private static MonetaryTotals totals(String lineExt, String tax, String payable) {
        return new MonetaryTotals(new BigDecimal(lineExt), null, null, new BigDecimal(lineExt),
                new BigDecimal(tax), new BigDecimal(payable), null, null, new BigDecimal(payable));
    }

    private static CanonicalInvoice invoice(String payable, String lineAmount, String quantity) {
        return CanonicalInvoice.builder()
                .documentNumber("INV-1")
                .issueDate(LocalDate.of(2026, 12, 1))
                .dueDate(LocalDate.of(2026, 12, 31))
                .paymentMeans(new PaymentMeans("58", "RF18539007547034", "SCOR",
                        new BankAccount("CH93 0076 2011 6238 5295 7", null, null, null), null))
                .paymentTerms(new PaymentTerms("Net 30", LocalDate.of(2026, 12, 31), 30,
                        new BigDecimal("2.00"), 10))
                .currencyCode("CHF")
                .buyerReference("BUYER-REF")
                .orderReference("ORD-9")
                .seller(party("Seller AG"))
                .buyer(party("Buyer AG"))
                .addLineItem(new LineItem("1", "Widget", null, new BigDecimal(quantity), "C62",
                        new BigDecimal("100.00"), null, new BigDecimal(lineAmount),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.1"), List.of(), null))
                .totals(totals(lineAmount, "8.10", payable))
                .build();
    }

    private static CanonicalOrder order(String payable, String lineAmount) {
        return new CanonicalOrder("ORD-1", LocalDate.of(2026, 12, 1), null, "CHF",
                "BUYER-REF", null, party("Buyer AG"), party("Seller AG"), null,
                List.of(new OrderLineItem("1", "Widget", null, new BigDecimal("2"), "C62",
                        new BigDecimal("50.00"), new BigDecimal(lineAmount), null, null, null, null)),
                totals(lineAmount, "0.00", payable), List.of(), List.of());
    }

    @Test
    void identicalInvoiceVerifies() {
        var outcome = verifier.verify(invoice("108.10", "100.00", "1"), new byte[0],
                stubCodec(invoice("108.10", "100.00", "1")));
        assertTrue(outcome.verified(), outcome.diagnostics().toString());
    }

    @Test
    void nullReparsedDocumentIsNotVerified() {
        var outcome = verifier.verify(invoice("108.10", "100.00", "1"), new byte[0], stubCodec(null));
        assertFalse(outcome.verified());
        assertEquals("POST_CONVERSION_EMPTY_OUTPUT", outcome.diagnostics().get(0).code());
    }

    @Test
    void wrongDocumentTypeIsNotVerified() {
        var outcome = verifier.verify(invoice("108.10", "100.00", "1"), new byte[0],
                stubCodec(order("100.00", "100.00")));
        assertFalse(outcome.verified());
        assertEquals("POST_CONVERSION_TYPE_MISMATCH", outcome.diagnostics().get(0).code());
    }

    @Test
    void orderAttributesAreActuallyCompared() {
        assertTrue(verifier.verify(order("100.00", "100.00"), new byte[0],
                stubCodec(order("100.00", "100.00"))).verified());

        var outcome = verifier.verify(order("100.00", "100.00"), new byte[0],
                stubCodec(order("90.00", "90.00")));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("totals.payableAmount")));
        assertTrue(outcome.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("lineItems[0].lineExtensionAmount")));
    }

    @Test
    void lineAmountAndQuantityChangesAreCaughtEvenWhenCountMatches() {
        var outcome = verifier.verify(invoice("108.10", "100.00", "1"), new byte[0],
                stubCodec(invoice("108.10", "50.00", "3")));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("lineItems[0].lineExtensionAmount")));
        assertTrue(outcome.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("lineItems[0].quantity")));
    }

    @Test
    void missingCurrencyInOutputIsMismatchNotNpe() {
        CanonicalInvoice out = CanonicalInvoice.builder()
                .documentNumber("INV-1").seller(party("Seller AG")).buyer(party("Buyer AG"))
                .totals(totals("100.00", "8.10", "108.10")).build();
        var outcome = verifier.verify(invoice("108.10", "100.00", "1"), new byte[0], stubCodec(out));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream().anyMatch(d -> d.fieldPath().equals("currencyCode")));
    }

    private static CanonicalInvoice invoiceWithPayment(String iban, String reference, String referenceType,
                                                       String code, LocalDate dueDate, Integer netDays) {
        CanonicalInvoice base = invoice("108.10", "100.00", "1");
        return CanonicalInvoice.builder()
                .documentNumber(base.documentNumber()).issueDate(base.issueDate()).dueDate(dueDate)
                .currencyCode(base.currencyCode()).buyerReference(base.buyerReference())
                .orderReference(base.orderReference()).seller(base.seller()).buyer(base.buyer())
                .paymentMeans(new PaymentMeans(code, reference, referenceType,
                        new BankAccount(iban, null, null, null), null))
                .paymentTerms(new PaymentTerms("Net 30", dueDate, netDays, new BigDecimal("2.00"), 10))
                .lineItems(base.lineItems()).totals(base.totals()).build();
    }

    @Test
    void paymentFieldChangesAreCaught() {
        var src = invoice("108.10", "100.00", "1");
        // IBAN spacing differences alone must not fail (normalized comparison).
        assertTrue(verifier.verify(src, new byte[0], stubCodec(invoiceWithPayment(
                "CH9300762011623852957", "RF18539007547034", "SCOR", "58",
                LocalDate.of(2026, 12, 31), 30))).verified());

        var ibanChanged = verifier.verify(src, new byte[0], stubCodec(invoiceWithPayment(
                "CH4431999123000889012", "RF18539007547034", "SCOR", "58",
                LocalDate.of(2026, 12, 31), 30)));
        assertFalse(ibanChanged.verified());
        assertTrue(ibanChanged.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("paymentMeans.bankAccount.iban")));

        var typeDowngraded = verifier.verify(src, new byte[0], stubCodec(invoiceWithPayment(
                "CH9300762011623852957", "RF18539007547034", "NON", "30",
                LocalDate.of(2026, 12, 31), 30)));
        assertFalse(typeDowngraded.verified());
        assertTrue(typeDowngraded.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("paymentMeans.referenceType")));
        assertTrue(typeDowngraded.diagnostics().stream()
                .anyMatch(d -> d.fieldPath().equals("paymentMeans.paymentMeansCode")));
    }

    @Test
    void dateAndTermsChangesAreCaught() {
        var src = invoice("108.10", "100.00", "1");
        var outcome = verifier.verify(src, new byte[0], stubCodec(invoiceWithPayment(
                "CH9300762011623852957", "RF18539007547034", "SCOR", "58",
                LocalDate.of(2027, 1, 15), null)));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream().anyMatch(d -> d.fieldPath().equals("dueDate")));
        assertTrue(outcome.diagnostics().stream().anyMatch(d -> d.fieldPath().equals("paymentTerms.dueDate")));
        assertTrue(outcome.diagnostics().stream().anyMatch(d -> d.fieldPath().equals("paymentTerms.netDays")));
    }

    @Test
    void lossWarningsMeanNotFullyVerified() {
        var src = invoice("108.10", "100.00", "1");
        var outcome = verifier.verify(src, new byte[0], stubCodec(invoice("108.10", "100.00", "1")),
                List.of(ConversionDiagnostic.warning("LOSS_LINE_ITEMS", "lineItems", "dropped"),
                        ConversionDiagnostic.warning("LOSS_TAX_BREAKDOWN", "taxSubtotals", "dropped")));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream().anyMatch(d ->
                d.code().equals("POST_CONVERSION_LOSSY_CONVERSION")
                        && d.message().contains("LOSS_LINE_ITEMS")
                        && d.message().contains("LOSS_TAX_BREAKDOWN")));
    }

    @Test
    void errorDiagnosticsMeanNotVerified() {
        // Best-effort conversion (failOnValidationError=false) proceeds despite
        // ERRORs; the output must not then claim full verification just because
        // the checked attributes survived (e.g. invalid-IBAN UBL -> CII).
        var src = invoice("108.10", "100.00", "1");
        var outcome = verifier.verify(src, new byte[0], stubCodec(invoice("108.10", "100.00", "1")),
                List.of(ConversionDiagnostic.error("INVALID_IBAN_CHECKSUM",
                                "paymentMeans.bankAccount.iban", "bad checksum"),
                        ConversionDiagnostic.error("INVALID_IBAN_CHECKSUM",
                                "paymentMeans.bankAccount.iban", "bad checksum"),
                        ConversionDiagnostic.error("LINE_TOTAL_MISMATCH", "lineItems[0]", "mismatch")));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream().anyMatch(d ->
                d.code().equals("POST_CONVERSION_ERROR_DIAGNOSTICS")
                        && d.message().contains("3 ERROR")
                        && d.message().contains("INVALID_IBAN_CHECKSUM")
                        && d.message().contains("LINE_TOTAL_MISMATCH")), outcome.diagnostics().toString());
    }

    @Test
    void defaultedValuesMeanNotVerified() {
        // Invented defaults (MISSING_VALUE_DEFAULTED) mean part of the output was
        // fabricated, not carried over: not fully verified, whether the default
        // was announced during conversion or only surfaces on re-parse.
        var src = invoice("108.10", "100.00", "1");
        var conversionDefaulted = verifier.verify(src, new byte[0],
                stubCodec(invoice("108.10", "100.00", "1")),
                List.of(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                        "lineItems[0].standardItemId", "schemeID defaulted to 0160")));
        assertFalse(conversionDefaulted.verified());
        assertTrue(conversionDefaulted.diagnostics().stream().anyMatch(d ->
                d.code().equals("POST_CONVERSION_DEFAULTED_VALUES")
                        && d.message().contains("lineItems[0].standardItemId")),
                conversionDefaulted.diagnostics().toString());

        var reparseDefaulted = verifier.verify(src, new byte[0],
                stubCodec(invoice("108.10", "100.00", "1"),
                        List.of(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                                "documentNumber", "invented on re-parse"))));
        assertFalse(reparseDefaulted.verified());
        assertTrue(reparseDefaulted.diagnostics().stream().anyMatch(d ->
                d.code().equals("POST_CONVERSION_DEFAULTED_VALUES")
                        && d.message().contains("documentNumber")),
                reparseDefaulted.diagnostics().toString());
    }

    @Test
    void unrelatedWarningsDoNotBlockVerification() {
        var src = invoice("108.10", "100.00", "1");
        var outcome = verifier.verify(src, new byte[0], stubCodec(invoice("108.10", "100.00", "1")),
                List.of(ConversionDiagnostic.info("SYNTHESIZED_SUMMARY_LINE", "lineItems", "info"),
                        ConversionDiagnostic.warning("SOME_OTHER_WARNING", "$", "warning")));
        assertTrue(outcome.verified(), outcome.diagnostics().toString());
    }

    @Test
    void reparseErrorsMeanNotVerified() {
        var src = invoice("108.10", "100.00", "1");
        var outcome = verifier.verify(src, new byte[0],
                stubCodec(invoice("108.10", "100.00", "1"),
                        List.of(ConversionDiagnostic.error("INVALID_IBAN", "paymentMeans", "bad"))));
        assertFalse(outcome.verified());
        assertTrue(outcome.diagnostics().stream()
                .anyMatch(d -> d.code().equals("POST_CONVERSION_REPARSE_ERROR")));
    }
}
