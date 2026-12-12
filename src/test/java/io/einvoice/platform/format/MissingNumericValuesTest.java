package io.einvoice.platform.format;

import io.einvoice.platform.format.swissqr.SwissQrBillCodec;
import io.einvoice.platform.format.xml.SapIdocInvoicCodec;
import io.einvoice.platform.format.xml.UblInvoiceCodec;
import io.einvoice.platform.format.xml.Yellowbill3Codec;
import io.einvoice.platform.model.CanonicalInvoice;
import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.model.InvoiceTypeCode;
import io.einvoice.platform.model.common.AllowanceCharge;
import io.einvoice.platform.model.common.BankAccount;
import io.einvoice.platform.model.common.LineItem;
import io.einvoice.platform.model.common.MonetaryTotals;
import io.einvoice.platform.model.common.Party;
import io.einvoice.platform.model.common.PaymentMeans;
import io.einvoice.platform.model.common.TaxCategory;
import io.einvoice.platform.spi.ConversionDiagnostic;
import io.einvoice.platform.spi.DiagnosticSeverity;
import io.einvoice.platform.spi.ParseResult;
import io.einvoice.platform.spi.SerializeResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A missing amount, price, quantity or tax rate must never silently become
 * 0.00 (or quantity 1): parsing preserves null and warns
 * MISSING_NUMERIC_VALUE; serializing warns MISSING_VALUE_DEFAULTED when the
 * target format forces a derived/default value. Genuine zero values in the
 * source do not warn. Plain unit tests, no Quarkus needed.
 */
class MissingNumericValuesTest {

    private final Yellowbill3Codec yellowbill3 = new Yellowbill3Codec();
    private final UblInvoiceCodec ubl = new UblInvoiceCodec();
    private final SapIdocInvoicCodec sap = new SapIdocInvoicCodec();
    private final SwissQrBillCodec swissQr = new SwissQrBillCodec();

    @Test
    void missingQuantityAndPriceArePreservedAsNullWithWarnings() throws IOException {
        String xml = readSampleText("/samples/sample-yellowbill-3.xml")
                .replace("<Quantity>5000</Quantity>", "")
                .replace("<UnitPrice>0.20</UnitPrice>", "");
        ParseResult<CanonicalInvoice> result = yellowbill3.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        LineItem line = result.document().lineItems().getFirst();
        assertNull(line.quantity(), "missing quantity must stay null, not default to 1");
        assertNull(line.unitPrice(), "missing unit price must stay null, not default to 0.00");
        assertWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].quantity");
        assertWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].unitPrice");
    }

    @Test
    void missingTaxRateIsPreservedAsNullWithWarning() throws IOException {
        String xml = readSampleText("/samples/sample-yellowbill-3.xml")
                .replace("<Rate>8.10</Rate>\n        </Tax>\n      </LineItem>", "</Tax>\n      </LineItem>");
        ParseResult<CanonicalInvoice> result = yellowbill3.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertNull(result.document().lineItems().getFirst().taxRatePercent());
        assertWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].taxRatePercent");
    }

    @Test
    void genuineZeroValuesDoNotWarn() throws IOException {
        String xml = readSampleText("/samples/sample-yellowbill-3.xml")
                .replace("<Quantity>5000</Quantity>", "<Quantity>0</Quantity>")
                .replace("<UnitPrice>0.20</UnitPrice>", "<UnitPrice>0.00</UnitPrice>")
                .replace("<LineAmount>1000.00</LineAmount>", "<LineAmount>0.00</LineAmount>");
        ParseResult<CanonicalInvoice> result = yellowbill3.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        LineItem line = result.document().lineItems().getFirst();
        assertEquals(0, BigDecimal.ZERO.compareTo(line.quantity()));
        assertEquals(0, BigDecimal.ZERO.compareTo(line.unitPrice()));
        assertNoWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].quantity");
        assertNoWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].unitPrice");
        assertNoWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].lineExtensionAmount");
    }

    @Test
    void sapMissingQuantityIsPreservedAsNullWithWarning() throws IOException {
        String xml = readSampleText("/samples/sample-sap-idoc.xml")
                .replaceFirst("<MENGE>[^<]*</MENGE>", "");
        ParseResult<CanonicalInvoice> result = sap.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertNull(result.document().lineItems().getFirst().quantity());
        assertWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "lineItems[0].quantity");
    }

    @Test
    void serializingMissingPriceAndRateWarnsInsteadOfSilentZero() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("INV-MISSING-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("2"), "HUR",
                        null, BigDecimal.ONE, new BigDecimal("200.00"),
                        null, null, null, TaxCategory.STANDARD, null, List.of(), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null, new BigDecimal("200.00"),
                        null, new BigDecimal("200.00"), null, null, new BigDecimal("200.00")))
                .build();

        SerializeResult out = ubl.serialize(invoice);
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "lineItems[0].unitPrice");
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "lineItems[0].taxRatePercent");
    }

    @Test
    void allowanceWithMissingAmountIsOmittedNotWrittenAsZero() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("INV-MISSING-2")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("1"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("100.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null))
                .addAllowanceCharge(new AllowanceCharge(false, "Unknown rebate", null,
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10")))
                .totals(new MonetaryTotals(new BigDecimal("100.00"), null, null, new BigDecimal("100.00"),
                        new BigDecimal("8.10"), new BigDecimal("108.10"), null, null, new BigDecimal("108.10")))
                .build();

        SerializeResult out = yellowbill3.serialize(invoice);
        String xml = new String(out.content(), StandardCharsets.UTF_8);
        assertFalse(xml.contains("<Amount>0.00</Amount>"), xml);
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "allowancesCharges[0].amount");
    }

    @Test
    void swissQrWithoutVatInfoPreservesUnknownTaxTotal() throws IOException {
        ParseResult<CanonicalInvoice> result = swissQr.parse(
                readSample("/samples/sample-swiss-qr-combined.txt"), DocumentType.INVOICE);

        assertEquals(0, new BigDecimal("450.00").compareTo(result.document().totals().payableAmount()));
        assertNull(result.document().totals().taxTotalAmount(),
                "unknown VAT split must stay null, not become an invented 0.00 tax total");
        assertWarning(result.diagnostics(), "MISSING_NUMERIC_VALUE", "totals.taxTotalAmount");
    }

    @Test
    void swissQrSerializeDoesNotInventZeroTaxRate() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("INV-QR-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, null,
                        PaymentMeans.REF_TYPE_NON,
                        new BankAccount("CH9300762011623852957", null, "Seller AG", null), null))
                .totals(new MonetaryTotals(null, null, null, null, null,
                        new BigDecimal("108.10"), null, null, new BigDecimal("108.10")))
                .build();

        SerializeResult out = swissQr.serialize(invoice);
        String payload = new String(out.content(), StandardCharsets.UTF_8);
        assertFalse(payload.contains("/32/"), payload);
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "taxSubtotals[0].ratePercent");
    }

    private static void assertWarning(List<ConversionDiagnostic> diagnostics, String code, String fieldPath) {
        assertTrue(diagnostics.stream().anyMatch(d -> code.equals(d.code())
                        && fieldPath.equals(d.fieldPath())
                        && d.severity() == DiagnosticSeverity.WARNING),
                "expected WARNING " + code + " at " + fieldPath + " in " + diagnostics);
    }

    private static void assertNoWarning(List<ConversionDiagnostic> diagnostics, String code, String fieldPath) {
        assertFalse(diagnostics.stream().anyMatch(d -> code.equals(d.code())
                        && fieldPath.equals(d.fieldPath())),
                "unexpected " + code + " at " + fieldPath + " in " + diagnostics);
    }

    private static byte[] readSample(String path) throws IOException {
        try (InputStream is = MissingNumericValuesTest.class.getResourceAsStream(path)) {
            if (is == null) {
                throw new IOException("Missing sample " + path);
            }
            return is.readAllBytes();
        }
    }

    private static String readSampleText(String path) throws IOException {
        return new String(readSample(path), StandardCharsets.UTF_8);
    }
}
