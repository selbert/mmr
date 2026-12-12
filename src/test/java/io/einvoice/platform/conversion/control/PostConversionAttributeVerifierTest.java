package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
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
        return new FormatCodec() {
            @Override
            public FormatDescriptor descriptor() {
                return new FormatDescriptor(FormatId.UBL_21, "stub", "1", "stub", "application/xml",
                        List.of(), "xml", Set.of(DocumentType.INVOICE, DocumentType.ORDER),
                        Set.of(FormatCapability.LINE_ITEMS, FormatCapability.TAX_BREAKDOWN,
                                FormatCapability.BUYER_REFERENCE, FormatCapability.ORDER_REFERENCE,
                                FormatCapability.CREDIT_NOTE));
            }

            @Override
            public DetectionResult detect(byte[] rawContent, String fileNameHint) {
                return DetectionResult.noMatch(FormatId.UBL_21);
            }

            @Override
            public ParseResult<? extends BusinessDocument> parse(byte[] rawContent, DocumentType documentType) {
                return new ParseResult<>(reparsed, null, List.of());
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
}
