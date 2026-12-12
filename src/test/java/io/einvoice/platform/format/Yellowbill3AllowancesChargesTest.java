package io.einvoice.platform.format;

import io.einvoice.platform.format.xml.UblInvoiceCodec;
import io.einvoice.platform.format.xml.Yellowbill3Codec;
import io.einvoice.platform.model.CanonicalInvoice;
import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.model.InvoiceTypeCode;
import io.einvoice.platform.model.common.AllowanceCharge;
import io.einvoice.platform.model.common.LineItem;
import io.einvoice.platform.model.common.MonetaryTotals;
import io.einvoice.platform.model.common.Party;
import io.einvoice.platform.model.common.TaxCategory;
import io.einvoice.platform.model.common.TaxSubtotal;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Yellowbill 3 claims ALLOWANCES_CHARGES support: document-level (and
 * line-level) allowances/charges must round-trip in detail, not collapse
 * into Summary totals only. Plain unit tests, no Quarkus needed.
 */
class Yellowbill3AllowancesChargesTest {

    private final Yellowbill3Codec yellowbill3 = new Yellowbill3Codec();
    private final UblInvoiceCodec ubl = new UblInvoiceCodec();

    @Test
    void parsesDocumentLevelAllowanceAndChargeDetail() throws IOException {
        CanonicalInvoice parsed = yellowbill3.parse(
                readSample("/samples/sample-yellowbill-3-allowances.xml"), DocumentType.INVOICE).document();

        assertEquals(2, parsed.allowancesCharges().size());
        AllowanceCharge discount = parsed.allowancesCharges().get(0);
        assertFalse(discount.chargeIndicator());
        assertEquals("Loyalty discount", discount.reason());
        assertEquals("95", discount.reasonCode());
        assertAmount("100.00", discount.amount());
        assertAmount("1000.00", discount.baseAmount());
        assertAmount("10.00", discount.multiplierPercent());
        assertEquals(TaxCategory.STANDARD, discount.taxCategory());
        assertAmount("8.10", discount.taxRatePercent());

        AllowanceCharge freight = parsed.allowancesCharges().get(1);
        assertTrue(freight.chargeIndicator());
        assertEquals("Freight charge", freight.reason());
        assertEquals("FC", freight.reasonCode());
        assertAmount("25.00", freight.amount());
        assertEquals(TaxCategory.STANDARD, freight.taxCategory());
        assertAmount("8.10", freight.taxRatePercent());
    }

    @Test
    void roundTripPreservesAllowanceChargeDetailAndTotals() throws IOException {
        CanonicalInvoice parsed = yellowbill3.parse(
                readSample("/samples/sample-yellowbill-3-allowances.xml"), DocumentType.INVOICE).document();

        SerializeResult out = yellowbill3.serialize(parsed);
        String xml = new String(out.content(), StandardCharsets.UTF_8);
        assertTrue(xml.contains("<AllowanceCharge>"), xml);
        assertTrue(xml.contains("<AllowanceTotalAmount>100.00</AllowanceTotalAmount>"), xml);
        assertTrue(xml.contains("<ChargeTotalAmount>25.00</ChargeTotalAmount>"), xml);

        CanonicalInvoice reparsed = yellowbill3.parse(out.content(), DocumentType.INVOICE).document();
        assertEquals(2, reparsed.allowancesCharges().size());
        AllowanceCharge discount = reparsed.allowancesCharges().get(0);
        assertFalse(discount.chargeIndicator());
        assertEquals("Loyalty discount", discount.reason());
        assertEquals("95", discount.reasonCode());
        assertAmount("100.00", discount.amount());
        assertAmount("1000.00", discount.baseAmount());
        assertAmount("10.00", discount.multiplierPercent());
        assertEquals(TaxCategory.STANDARD, discount.taxCategory());
        assertAmount("8.10", discount.taxRatePercent());
        AllowanceCharge freight = reparsed.allowancesCharges().get(1);
        assertTrue(freight.chargeIndicator());
        assertAmount("25.00", freight.amount());
        assertAmount("100.00", reparsed.totals().allowanceTotalAmount());
        assertAmount("25.00", reparsed.totals().chargeTotalAmount());
    }

    @Test
    void allowanceFromUblSurvivesConversionToYellowbill3() {
        CanonicalInvoice invoice = invoiceWithAllowance();
        CanonicalInvoice fromUbl = ubl.parse(ubl.serialize(invoice).content(), DocumentType.INVOICE).document();
        assertEquals(1, fromUbl.allowancesCharges().size());

        SerializeResult yb3 = yellowbill3.serialize(fromUbl);
        CanonicalInvoice reparsed = yellowbill3.parse(yb3.content(), DocumentType.INVOICE).document();
        assertEquals(1, reparsed.allowancesCharges().size());
        AllowanceCharge ac = reparsed.allowancesCharges().getFirst();
        assertFalse(ac.chargeIndicator());
        assertEquals("Volume rebate", ac.reason());
        assertAmount("20.00", ac.amount());
        assertEquals(TaxCategory.STANDARD, ac.taxCategory());
        assertAmount("8.10", ac.taxRatePercent());
        // Summary allowance total is derived from the detail when totals lack it.
        assertAmount("20.00", reparsed.totals().allowanceTotalAmount());
    }

    @Test
    void lineLevelAllowanceRoundTrips() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("YB3-LINE-AC")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Service", null, new BigDecimal("2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("180.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"),
                        List.of(new AllowanceCharge(false, "Line discount", null,
                                new BigDecimal("20.00"), new BigDecimal("200.00"), null,
                                TaxCategory.STANDARD, new BigDecimal("8.10"))), null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("180.00"), new BigDecimal("14.58"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("180.00"), null, null, new BigDecimal("180.00"),
                        new BigDecimal("14.58"), new BigDecimal("194.58"), null, null, new BigDecimal("194.58")))
                .build();

        CanonicalInvoice reparsed = yellowbill3.parse(
                yellowbill3.serialize(invoice).content(), DocumentType.INVOICE).document();
        assertEquals(1, reparsed.lineItems().getFirst().allowancesCharges().size());
        AllowanceCharge ac = reparsed.lineItems().getFirst().allowancesCharges().getFirst();
        assertFalse(ac.chargeIndicator());
        assertEquals("Line discount", ac.reason());
        assertAmount("20.00", ac.amount());
    }

    private static CanonicalInvoice invoiceWithAllowance() {
        return CanonicalInvoice.builder()
                .documentNumber("INV-AC-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("200.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null))
                .addAllowanceCharge(new AllowanceCharge(false, "Volume rebate", "95",
                        new BigDecimal("20.00"), new BigDecimal("200.00"), new BigDecimal("10.00"),
                        TaxCategory.STANDARD, new BigDecimal("8.10")))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("180.00"), new BigDecimal("14.58"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null, new BigDecimal("180.00"),
                        new BigDecimal("14.58"), new BigDecimal("194.58"), null, null, new BigDecimal("194.58")))
                .build();
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    private static byte[] readSample(String path) throws IOException {
        try (InputStream is = Yellowbill3AllowancesChargesTest.class.getResourceAsStream(path)) {
            if (is == null) {
                throw new IOException("Missing sample " + path);
            }
            return is.readAllBytes();
        }
    }
}
