package io.einvoice.platform.engine;

import io.einvoice.platform.model.CanonicalInvoice;
import io.einvoice.platform.model.CanonicalOrder;
import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.model.common.OrderLineItem;
import io.einvoice.platform.model.common.Party;
import io.einvoice.platform.spi.ConversionDiagnostic;
import io.einvoice.platform.spi.DetectionResult;
import io.einvoice.platform.spi.DiagnosticSeverity;
import io.einvoice.platform.spi.FormatId;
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
    FormatDetectionService detectionService;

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
        assertTrue(result.verified(), "Order -> Order conversion should verify cleanly");
        assertFalse(result.hasErrors());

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
            }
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
