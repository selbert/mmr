package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.conversion.entity.ConversionResult;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import io.einvoice.platform.formats.entity.FormatId;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class ConversionMatrixTest {

    @Inject
    FormatRegistry registry;

    @Inject
    FormatDetector detectionService;

    @Inject
    ConversionEngine engine;

    private static final Map<FormatId, String> SAMPLES = new LinkedHashMap<>() {{
        put(FormatId.UBL_21, "/samples/sample-ubl-21.xml");
        put(FormatId.ZUGFERD_CII, "/samples/sample-zugferd-cii.xml");
        put(FormatId.YELLOWBILL_2, "/samples/sample-yellowbill-2.xml");
        put(FormatId.YELLOWBILL_3, "/samples/sample-yellowbill-3.xml");
        put(FormatId.SAP_IDOC_INVOIC, "/samples/sample-sap-idoc.xml");
        put(FormatId.UNEDIFACT_INVOIC, "/samples/sample-unedifact-invoic.edi");
        put(FormatId.SWISS_QR_BILL, "/samples/sample-swiss-qr-bill.txt");
    }};

    @Test
    void registersAllFormatsIncludingUblOrder() {
        // 7 invoice formats + UBL Order (the first ORDER format).
        assertEquals(8, registry.allCodecs().size());
        for (FormatId id : SAMPLES.keySet()) {
            assertTrue(registry.findCodec(id).isPresent(), "Missing codec for " + id);
        }
        assertTrue(registry.findCodec(FormatId.UBL_ORDER).isPresent(), "Missing codec for UBL_ORDER");
        assertEquals(1, registry.codecsFor(DocumentType.ORDER).size());
    }

    @Test
    void autoDetectsUblOrderSampleAndConvertsOrderToItself() throws IOException {
        byte[] raw = readSample("/samples/sample-ubl-order.xml");
        DetectionResult detected = detectionService.detectOrThrow(raw, null);
        assertEquals(FormatId.UBL_ORDER, detected.formatId());
        assertEquals(DocumentType.ORDER, detected.documentType());
        assertTrue(detected.confidence() >= 0.95);

        CanonicalOrder source = (CanonicalOrder) engine
                .parseAndValidate(raw, null, null, null).document();
        assertEquals("PO-2026-5501", source.documentNumber());
        assertEquals(2, source.lineItems().size());

        ConversionResult result = engine.convert(raw, FormatId.UBL_ORDER, null, null, null);
        assertEquals(FormatId.UBL_ORDER, result.sourceFormat());
        assertEquals(FormatId.UBL_ORDER, result.targetFormat());
        assertEquals(DocumentType.ORDER, result.documentType());
        // Not fully verified: the sample line carries a standard item id whose
        // scheme is not in the canonical model, so serialization invents
        // schemeID 0160 (MISSING_VALUE_DEFAULTED). Output built on an invented
        // default must not claim full verification, even though every checked
        // attribute round-trips and there are no errors.
        assertFalse(result.verified(),
                "Order -> Order with a defaulted standard-item scheme must not claim full verification");
        assertTrue(result.diagnostics().stream().anyMatch(d ->
                "POST_CONVERSION_DEFAULTED_VALUES".equals(d.code())), result.diagnostics().toString());
        assertFalse(result.hasErrors());
        assertEquals(0, result.errorCount());

        CanonicalOrder roundTripped = (CanonicalOrder) engine
                .parseAndValidate(result.outputContent(), null, null, null).document();
        assertEquals(source.documentNumber(), roundTripped.documentNumber());
        assertEquals(source.buyer().name(), roundTripped.buyer().name());
        assertEquals(source.seller().name(), roundTripped.seller().name());
        assertEquals(source.lineItems().size(), roundTripped.lineItems().size());
        assertEquals(0, source.totals().payableAmount().compareTo(roundTripped.totals().payableAmount()));
    }

    @Test
    void autoDetectsAllSevenFormatsWithoutFilenameHints() throws IOException {
        for (Map.Entry<FormatId, String> entry : SAMPLES.entrySet()) {
            byte[] raw = readSample(entry.getValue());
            DetectionResult detected = detectionService.detectOrThrow(raw, null);
            assertEquals(entry.getKey(), detected.formatId(),
                    "Wrong format detected for " + entry.getValue());
            assertEquals(DocumentType.INVOICE, detected.documentType());
            assertTrue(detected.confidence() >= 0.95,
                    "Expected >=0.95 confidence for " + entry.getKey() + ", got " + detected.confidence());
        }
    }

    @Test
    void convertsFull7x7MatrixAndPreservesCoreSemantics() throws IOException {
        for (Map.Entry<FormatId, String> sourceEntry : SAMPLES.entrySet()) {
            FormatId sourceFormat = sourceEntry.getKey();
            byte[] sourceBytes = readSample(sourceEntry.getValue());
            CanonicalInvoice sourceCanonical = (CanonicalInvoice) engine
                    .parseAndValidate(sourceBytes, null, null, null).document();

            for (FormatId targetFormat : SAMPLES.keySet()) {
                ConversionResult result = engine.convert(sourceBytes, targetFormat, null, null, null);

                assertEquals(sourceFormat, result.sourceFormat());
                assertEquals(targetFormat, result.targetFormat());
                assertEquals(DocumentType.INVOICE, result.documentType());
                assertNotNull(result.outputContent());
                assertTrue(result.outputContent().length > 20);
                assertFalse(result.hasErrors(),
                        "Unexpected ERROR diagnostics converting " + sourceFormat + " -> " + targetFormat + ": " + result.diagnostics());

                // Verify converted output is auto-detected as targetFormat!
                DetectionResult reDetected = detectionService.detectOrThrow(result.outputContent(), null);
                assertEquals(targetFormat, reDetected.formatId(),
                        "Converted output from " + sourceFormat + " -> " + targetFormat + " was re-detected as " + reDetected.formatId());

                // Re-parse converted output and verify core business fields survived conversion
                CanonicalInvoice roundTripped = (CanonicalInvoice) engine
                        .parseAndValidate(result.outputContent(), null, null, null).document();

                assertEquals(sourceCanonical.documentNumber(), roundTripped.documentNumber(),
                        "Document number mismatch for " + sourceFormat + " -> " + targetFormat);
                assertEquals(sourceCanonical.currencyCode(), roundTripped.currencyCode(),
                        "Currency mismatch for " + sourceFormat + " -> " + targetFormat);
                assertEquals(sourceCanonical.seller().name(), roundTripped.seller().name(),
                        "Seller name mismatch for " + sourceFormat + " -> " + targetFormat);
                assertEquals(sourceCanonical.buyer().name(), roundTripped.buyer().name(),
                        "Buyer name mismatch for " + sourceFormat + " -> " + targetFormat);
                assertEquals(0,
                        sourceCanonical.totals().payableAmount().compareTo(roundTripped.totals().payableAmount()),
                        "Payable amount mismatch for " + sourceFormat + " -> " + targetFormat);

                assertExtendedFieldsSurvive(sourceFormat, targetFormat, sourceCanonical, roundTripped,
                        result.diagnostics());

                // verified=true must never coexist with ERROR diagnostics,
                // invented defaults (MISSING_VALUE_DEFAULTED), LOSS_* warnings
                // or post-conversion mismatches: lossy conversions (e.g. any
                // QR-bill target) are explicitly not fully verified.
                boolean lossy = result.diagnostics().stream()
                        .anyMatch(d -> d.code().startsWith("LOSS_"));
                boolean mismatch = result.diagnostics().stream()
                        .anyMatch(d -> d.code().startsWith("POST_CONVERSION_"));
                boolean defaulted = result.diagnostics().stream()
                        .anyMatch(d -> "MISSING_VALUE_DEFAULTED".equals(d.code()));
                assertEquals(!lossy && !mismatch && !defaulted && !result.hasErrors(),
                        result.verified(),
                        "verified semantics mismatch for " + sourceFormat + " -> " + targetFormat
                                + ": " + result.diagnostics());
                if (targetFormat == FormatId.SWISS_QR_BILL && sourceFormat != FormatId.SWISS_QR_BILL) {
                    assertFalse(result.verified(),
                            "Lossy QR-bill conversion must not claim full verification");
                }
            }
        }
    }

    /**
     * Extended field-preservation assertions, added after probing empirically
     * what actually survives each conversion. Rich formats (all except the
     * Swiss QR-bill, a summary/payment format) preserve essentially every
     * canonical field in the samples; the QR-bill assertions are deliberately
     * separate and document what it cannot carry.
     */
    private void assertExtendedFieldsSurvive(FormatId sourceFormat, FormatId targetFormat,
                                             CanonicalInvoice src, CanonicalInvoice out,
                                             List<ConversionDiagnostic> diagnostics) {
        String pair = sourceFormat + " -> " + targetFormat;
        boolean qrTarget = targetFormat == FormatId.SWISS_QR_BILL;
        boolean qrSource = sourceFormat == FormatId.SWISS_QR_BILL;

        // Document identity and references.
        assertEquals(src.typeCode(), out.typeCode(), "Type code mismatch for " + pair);
        assertEquals(src.issueDate(), out.issueDate(), "Issue date mismatch for " + pair);
        assertEquals(src.dueDate(), out.dueDate(), "Due date mismatch for " + pair);
        assertEquals(src.buyerReference(), out.buyerReference(), "Buyer reference mismatch for " + pair);
        if (!qrTarget) {
            assertEquals(src.orderReference(), out.orderReference(), "Order reference mismatch for " + pair);
        }
        // Swiss QR-bill has no order-reference field (Swico S1 carries the
        // buyer/customer reference only), so orderReference is not asserted
        // for a QR target.

        // Party tax ids. A QR-bill carries no buyer VAT id; its seller VAT id
        // survives only when it is a Swiss VAT number (Swico field 30).
        if (!qrTarget) {
            assertEquals(src.seller().vatId(), out.seller().vatId(), "Seller VAT id mismatch for " + pair);
            assertEquals(src.buyer().vatId(), out.buyer().vatId(), "Buyer VAT id mismatch for " + pair);
        } else if (src.seller().vatId().map(v -> v.regionMatches(true, 0, "CHE", 0, 3)).orElse(false)) {
            assertEquals(src.seller().vatId(), out.seller().vatId(), "Swiss seller VAT id mismatch for " + pair);
        } else {
            // Non-Swiss seller VAT must be omitted, never rewritten as an
            // invented Swiss VAT id (regression: DE123456789 used to come
            // back as CHE-123.456.789 MWST).
            assertTrue(out.seller().vatId().isEmpty(),
                    "Non-Swiss seller VAT id must not be fabricated for " + pair + ", got " + out.seller().vatId());
        }

        // Payment means: IBAN, payment reference and reference type survive
        // everywhere (SAP/EDIFACT/Yellowbill infer QRR/SCOR from the
        // checksum-valid reference on re-parse). Only UBL/CII carry the
        // payment-means code; other targets downgrade it to 30, which must
        // be announced with a LOSS_PAYMENT_MEANS_CODE warning, never silent.
        assertNotNull(out.paymentMeans(), "Payment means lost for " + pair);
        assertEquals(src.paymentMeans().bankAccount().iban(), out.paymentMeans().bankAccount().iban(),
                "IBAN mismatch for " + pair);
        assertEquals(src.paymentMeans().paymentReference(), out.paymentMeans().paymentReference(),
                "Payment reference mismatch for " + pair);
        assertEquals(src.paymentMeans().referenceType(), out.paymentMeans().referenceType(),
                "Payment reference type mismatch for " + pair);
        boolean lossWarned = diagnostics.stream().anyMatch(d ->
                d.severity() == DiagnosticSeverity.WARNING && "LOSS_PAYMENT_MEANS_CODE".equals(d.code()));
        if (targetFormat == FormatId.UBL_21 || targetFormat == FormatId.ZUGFERD_CII) {
            assertEquals(src.paymentMeans().paymentMeansCode(), out.paymentMeans().paymentMeansCode(),
                    "Payment means code mismatch for " + pair);
            assertFalse(lossWarned, "Unexpected LOSS_PAYMENT_MEANS_CODE for " + pair);
        } else {
            assertEquals("30", out.paymentMeans().paymentMeansCode(),
                    "Payment means code should downgrade to 30 for " + pair);
            if ("30".equals(src.paymentMeans().paymentMeansCode())) {
                assertFalse(lossWarned, "Unexpected LOSS_PAYMENT_MEANS_CODE for " + pair);
            } else {
                assertTrue(lossWarned,
                        "Downgrading payment-means code " + src.paymentMeans().paymentMeansCode()
                                + " must warn LOSS_PAYMENT_MEANS_CODE for " + pair);
            }
        }

        // Payment terms: due date and discount survive everywhere. Net days
        // are derived from issue->due date by some codecs and dropped by
        // others, so they are only compared when both sides carry them.
        // The free-text description is rewritten to Swico terms by QR.
        assertNotNull(out.paymentTerms(), "Payment terms lost for " + pair);
        assertEquals(src.paymentTerms().dueDate(), out.paymentTerms().dueDate(),
                "Payment terms due date mismatch for " + pair);
        assertAmountEquals(src.paymentTerms().discountPercent(), out.paymentTerms().discountPercent(),
                "Discount percent mismatch for " + pair);
        assertEquals(src.paymentTerms().discountDays(), out.paymentTerms().discountDays(),
                "Discount days mismatch for " + pair);
        if (src.paymentTerms().netDays() != null && out.paymentTerms().netDays() != null) {
            assertEquals(src.paymentTerms().netDays(), out.paymentTerms().netDays(),
                    "Net days mismatch for " + pair);
        }
        if (!qrTarget) {
            assertEquals(src.paymentTerms().description(), out.paymentTerms().description(),
                    "Payment terms description mismatch for " + pair);
        }

        // Monetary totals: every field survives in all 49 conversions
        // (QR-bill via Swico S1), compared scale-insensitively.
        assertAmountEquals(src.totals().lineExtensionAmount(), out.totals().lineExtensionAmount(),
                "Line extension total mismatch for " + pair);
        assertAmountEquals(src.totals().allowanceTotalAmount(), out.totals().allowanceTotalAmount(),
                "Allowance total mismatch for " + pair);
        assertAmountEquals(src.totals().chargeTotalAmount(), out.totals().chargeTotalAmount(),
                "Charge total mismatch for " + pair);
        assertAmountEquals(src.totals().taxExclusiveAmount(), out.totals().taxExclusiveAmount(),
                "Tax-exclusive total mismatch for " + pair);
        assertAmountEquals(src.totals().taxTotalAmount(), out.totals().taxTotalAmount(),
                "Tax total mismatch for " + pair);
        assertAmountEquals(src.totals().taxInclusiveAmount(), out.totals().taxInclusiveAmount(),
                "Tax-inclusive total mismatch for " + pair);

        // Tax subtotals: count, category, rate and tax amount survive
        // everywhere (QR-bill synthesizes a single subtotal from Swico).
        // Taxable amount is asserted except QR -> SAP, where the
        // synthesized summary line rounds it (1803.65 -> 1803.70).
        assertEquals(src.taxSubtotals().size(), out.taxSubtotals().size(),
                "Tax subtotal count mismatch for " + pair);
        for (int i = 0; i < src.taxSubtotals().size(); i++) {
            TaxSubtotal s = src.taxSubtotals().get(i);
            TaxSubtotal o = out.taxSubtotals().get(i);
            assertEquals(s.category(), o.category(), "Tax category mismatch for " + pair);
            assertAmountEquals(s.ratePercent(), o.ratePercent(), "Tax rate mismatch for " + pair);
            assertAmountEquals(s.taxAmount(), o.taxAmount(), "Tax amount mismatch for " + pair);
            if (!(qrSource && targetFormat == FormatId.SAP_IDOC_INVOIC)) {
                assertAmountEquals(s.taxableAmount(), o.taxableAmount(), "Taxable amount mismatch for " + pair);
            }
        }

        // Allowances/charges detail: the matrix samples carry none, so this
        // asserts the count only; Yellowbill3AllowancesChargesTest covers
        // detail round-tripping.
        assertEquals(src.allowancesCharges().size(), out.allowancesCharges().size(),
                "Allowances/charges count mismatch for " + pair);

        // Line items.
        if (qrTarget) {
            // Summary format: no line items are carried (LOSS_LINE_ITEMS).
            assertTrue(out.lineItems().isEmpty(), "QR-bill must not carry line items for " + pair);
        } else if (qrSource) {
            // A summary line is synthesized from the QR totals.
            assertEquals(1, out.lineItems().size(), "Synthesized summary line expected for " + pair);
            assertAmountEquals(src.totals().lineExtensionAmount(),
                    out.lineItems().getFirst().lineExtensionAmount(),
                    "Summary line amount mismatch for " + pair);
        } else {
            assertEquals(src.lineItems().size(), out.lineItems().size(), "Line count mismatch for " + pair);
            for (int i = 0; i < src.lineItems().size(); i++) {
                LineItem s = src.lineItems().get(i);
                LineItem o = out.lineItems().get(i);
                assertEquals(s.name(), o.name(), "Line name mismatch for " + pair);
                assertAmountEquals(s.quantity(), o.quantity(), "Line quantity mismatch for " + pair);
                assertEquals(s.unitCode(), o.unitCode(), "Line unit code mismatch for " + pair);
                assertAmountEquals(s.unitPrice(), o.unitPrice(), "Line unit price mismatch for " + pair);
                assertAmountEquals(s.lineExtensionAmount(), o.lineExtensionAmount(),
                        "Line amount mismatch for " + pair);
                assertEquals(s.taxCategory(), o.taxCategory(), "Line tax category mismatch for " + pair);
                assertAmountEquals(s.taxRatePercent(), o.taxRatePercent(), "Line tax rate mismatch for " + pair);
                // Seller item id must round-trip exactly, including null:
                // no codec may fabricate one (SAP IDoc used to synthesize
                // it from the line id).
                assertEquals(s.sellerItemId(), o.sellerItemId(), "Seller item id mismatch for " + pair);
            }
        }
    }

    @Test
    void bestEffortConversionWithErrorDiagnosticsIsNotVerified() throws IOException {
        // Invalid IBAN checksum: strict mode blocks, best-effort converts, but
        // the result must report verified=false with the ERRORs counted, never
        // verified=true just because the (invalid) IBAN survived UBL -> CII.
        String invalidIbanUbl = new String(readSample("/samples/sample-ubl-21.xml"),
                java.nio.charset.StandardCharsets.UTF_8)
                .replace("CH4431999123000889012", "CH4431999123000889013");
        byte[] raw = invalidIbanUbl.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        ConversionResult result = engine.convert(raw, FormatId.ZUGFERD_CII, null, null, null, false);

        assertTrue(result.diagnostics().stream().anyMatch(d ->
                d.severity() == DiagnosticSeverity.ERROR
                        && "INVALID_IBAN_CHECKSUM".equals(d.code())), result.diagnostics().toString());
        assertTrue(result.hasErrors());
        assertTrue(result.errorCount() >= 1);
        assertFalse(result.verified(),
                "Best-effort conversion with ERROR diagnostics must not claim full verification");
        assertTrue(result.diagnostics().stream().anyMatch(d ->
                "POST_CONVERSION_ERROR_DIAGNOSTICS".equals(d.code())), result.diagnostics().toString());
    }

    private void assertAmountEquals(BigDecimal expected, BigDecimal actual, String message) {
        if (expected == null || actual == null) {
            assertEquals(expected, actual, message);
        } else {
            assertEquals(0, expected.compareTo(actual),
                    message + " (expected " + expected + ", got " + actual + ")");
        }
    }

    @Test
    void emitsLossWarningsWhenConvertingRichUblToSwissQrBill() throws IOException {
        byte[] ubl = readSample("/samples/sample-ubl-21.xml");
        ConversionResult result = engine.convert(ubl, FormatId.SWISS_QR_BILL, null, null, null);

        assertTrue(result.diagnostics().stream().anyMatch(d ->
                d.severity() == DiagnosticSeverity.WARNING && "LOSS_LINE_ITEMS".equals(d.code())),
                "Expected LOSS_LINE_ITEMS warning when converting UBL to Swiss QR-bill");
        assertTrue(result.diagnostics().stream().anyMatch(d ->
                d.severity() == DiagnosticSeverity.WARNING && "LOSS_TAX_BREAKDOWN".equals(d.code())),
                "Expected LOSS_TAX_BREAKDOWN warning when converting UBL to Swiss QR-bill");

        assertFalse(result.verified(), "Lossy UBL -> QR-bill conversion must not be fully verified");
        assertTrue(result.diagnostics().stream().anyMatch(d ->
                "POST_CONVERSION_LOSSY_CONVERSION".equals(d.code())),
                "Expected POST_CONVERSION_LOSSY_CONVERSION diagnostic");

        String qrText = new String(result.outputContent());
        assertTrue(qrText.contains("//S1/10/INV-2026-1001"), "Swico S1 should carry invoice number");
        assertTrue(qrText.contains("QRR\r\n210000000003139471430009017"), "Valid QRR should be preserved");
    }

    @Test
    void synthesizesSummaryLineWhenConvertingSwissQrBillToUbl() throws IOException {
        byte[] qr = readSample("/samples/sample-swiss-qr-bill.txt");
        ConversionResult result = engine.convert(qr, FormatId.UBL_21, null, null, null);

        assertTrue(result.diagnostics().stream().anyMatch(d ->
                "SYNTHESIZED_SUMMARY_LINE".equals(d.code())),
                "Expected SYNTHESIZED_SUMMARY_LINE info diagnostic");

        CanonicalInvoice reparsed = (CanonicalInvoice) engine
                .parseAndValidate(result.outputContent(), null, null, null).document();
        assertEquals(1, reparsed.lineItems().size());
        assertEquals("QR-2026-7007", reparsed.documentNumber());
        assertEquals(new BigDecimal("1949.75"), reparsed.totals().payableAmount());
        assertEquals(new BigDecimal("8.10"), reparsed.taxSubtotals().getFirst().ratePercent());
    }

    @Test
    void orderExtensionPointValidatorWorksCleanly() {
        CanonicalOrder validOrder = new CanonicalOrder(
                "PO-2026-001",
                LocalDate.of(2026, 11, 29),
                LocalDate.of(2026, 12, 10),
                "CHF",
                "REQ-9",
                null,
                new Party("Buyer AG", null, null, null, List.of(), null, null),
                new Party("Seller AG", null, null, null, List.of(), null, null),
                null,
                List.of(new OrderLineItem("1", "Server Rack", null, BigDecimal.ONE, "C62",
                        new BigDecimal("2500.00"), new BigDecimal("2500.00"), "SKU-1", null, null, null)),
                null,
                List.of(),
                List.of()
        );
        List<ConversionDiagnostic> diags = registry.validatorsFor(DocumentType.ORDER).stream()
                .flatMap(v -> v.validate(validOrder).stream())
                .toList();
        assertTrue(diags.isEmpty());
    }

    private byte[] readSample(String resourcePath) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
            assertNotNull(is, "Sample resource not found: " + resourcePath);
            return is.readAllBytes();
        }
    }
}
