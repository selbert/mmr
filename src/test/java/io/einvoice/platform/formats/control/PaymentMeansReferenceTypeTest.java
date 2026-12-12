package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.control.CapabilityLossAnalyzer;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.formats.entity.FormatCapability;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for review findings (a) and (b): the payment-means code
 * must not be silently downgraded to 30, and a checksum-valid SCOR
 * reference must not be re-parsed as type NON by SAP/EDIFACT/Yellowbill.
 */
class PaymentMeansReferenceTypeTest {

    private static final String VALID_SCOR = "RF18539007547034";
    private static final String VALID_QRR = "210000000003139471430009017";

    @Test
    void sapReparsesScorReferenceAsScor() throws IOException {
        String xml = readSampleText("/samples/sample-sap-idoc.xml")
                .replace("<E1EDK03 SEGMENT=\"1\">",
                        "<E1EDK02 SEGMENT=\"1\"><QUALF>044</QUALF><BELNR>" + VALID_SCOR
                                + "</BELNR></E1EDK02>\n    <E1EDK03 SEGMENT=\"1\">");
        CanonicalInvoice parsed = parse(new SapIdocInvoicCodec(), xml);
        assertEquals(VALID_SCOR, parsed.paymentMeans().paymentReference());
        assertEquals(PaymentMeans.REF_TYPE_SCOR, parsed.paymentMeans().referenceType());
    }

    @Test
    void edifactReparsesScorReferenceAsScor() throws IOException {
        String edi = readSampleText("/samples/sample-unedifact-invoic.edi")
                .replace("RFF+ON:PO-EDI-3312'", "RFF+ON:PO-EDI-3312'\nRFF+PQ:" + VALID_SCOR + "'");
        CanonicalInvoice parsed = parse(new UnEdifactInvoicCodec(), edi);
        assertEquals(VALID_SCOR, parsed.paymentMeans().paymentReference());
        assertEquals(PaymentMeans.REF_TYPE_SCOR, parsed.paymentMeans().referenceType());
    }

    @Test
    void yellowbill2InfersScorWhenReferenceTypeAbsent() throws IOException {
        String xml = readSampleText("/samples/sample-yellowbill-2.xml")
                .replace("<ReferenceType>QRR</ReferenceType>", "")
                .replace(VALID_QRR, VALID_SCOR);
        CanonicalInvoice parsed = parse(new Yellowbill2Codec(), xml);
        assertEquals(VALID_SCOR, parsed.paymentMeans().paymentReference());
        assertEquals(PaymentMeans.REF_TYPE_SCOR, parsed.paymentMeans().referenceType());
    }

    @Test
    void yellowbill3InfersScorWhenReferenceTypeAbsent() throws IOException {
        String xml = readSampleText("/samples/sample-yellowbill-3.xml")
                .replace("<ReferenceType>QRR</ReferenceType>", "")
                .replace(VALID_QRR, VALID_SCOR);
        CanonicalInvoice parsed = parse(new Yellowbill3Codec(), xml);
        assertEquals(VALID_SCOR, parsed.paymentMeans().paymentReference());
        assertEquals(PaymentMeans.REF_TYPE_SCOR, parsed.paymentMeans().referenceType());
    }

    @Test
    void onlyUblAndCiiDeclarePaymentMeansCodeCapability() {
        assertTrue(new UblInvoiceCodec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
        assertTrue(new ZugferdCiiCodec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
        assertFalse(new Yellowbill2Codec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
        assertFalse(new Yellowbill3Codec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
        assertFalse(new SapIdocInvoicCodec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
        assertFalse(new UnEdifactInvoicCodec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
        assertFalse(new SwissQrBillCodec().descriptor().supports(FormatCapability.PAYMENT_MEANS_CODE));
    }

    @Test
    void sepaCodeWarnsOnTargetsThatCannotCarryIt() {
        CapabilityLossAnalyzer analyzer = new CapabilityLossAnalyzer();
        CanonicalInvoice sepa = invoiceWithCode(PaymentMeans.CODE_SEPA_CREDIT_TRANSFER);

        for (var codec : List.of(new Yellowbill2Codec(), new Yellowbill3Codec(),
                new SapIdocInvoicCodec(), new UnEdifactInvoicCodec(), new SwissQrBillCodec())) {
            List<ConversionDiagnostic> warnings = analyzer.analyze(sepa, codec.descriptor());
            assertTrue(warnings.stream().anyMatch(d -> "LOSS_PAYMENT_MEANS_CODE".equals(d.code())),
                    "Expected LOSS_PAYMENT_MEANS_CODE for target " + codec.descriptor().id());
        }
        for (var codec : List.of(new UblInvoiceCodec(), new ZugferdCiiCodec())) {
            List<ConversionDiagnostic> warnings = analyzer.analyze(sepa, codec.descriptor());
            assertTrue(warnings.stream().noneMatch(d -> "LOSS_PAYMENT_MEANS_CODE".equals(d.code())),
                    "No loss expected for target " + codec.descriptor().id());
        }
    }

    @Test
    void creditTransferCodeDoesNotWarn() {
        CapabilityLossAnalyzer analyzer = new CapabilityLossAnalyzer();
        CanonicalInvoice creditTransfer = invoiceWithCode(PaymentMeans.CODE_CREDIT_TRANSFER);
        List<ConversionDiagnostic> warnings = analyzer.analyze(creditTransfer,
                new SapIdocInvoicCodec().descriptor());
        assertTrue(warnings.stream().noneMatch(d -> "LOSS_PAYMENT_MEANS_CODE".equals(d.code())));
    }

    private static CanonicalInvoice invoiceWithCode(String code) {
        return CanonicalInvoice.builder()
                .documentNumber("INV-1")
                .currencyCode("CHF")
                .paymentMeans(new PaymentMeans(code, VALID_SCOR, PaymentMeans.REF_TYPE_SCOR, null, null))
                .build();
    }

    private static CanonicalInvoice parse(io.einvoice.platform.formats.entity.FormatCodec codec, String content) {
        CanonicalInvoice parsed = (CanonicalInvoice) codec
                .parse(content.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE).document();
        assertNotNull(parsed.paymentMeans(), "Payment means expected");
        return parsed;
    }

    private static String readSampleText(String path) throws IOException {
        try (InputStream is = PaymentMeansReferenceTypeTest.class.getResourceAsStream(path)) {
            assertNotNull(is, "Sample resource not found: " + path);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
