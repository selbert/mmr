package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hand-computed EN 16931 BG-22 totals derivations:
 * BT-109 = BT-106 - BT-107 + BT-108, BT-112 = BT-109 + BT-110,
 * BT-115 = BT-112 - BT-113 + BT-114, BT-110 = sum of BT-117,
 * BT-116 = line nets of the category - allowances + charges of the category.
 */
class CodecUtilsTotalsTest {

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static LineItem line(String id, String amount, String ratePercent) {
        return new LineItem(id, "Item " + id, null, BigDecimal.ONE, "C62",
                bd(amount), BigDecimal.ONE, bd(amount), null, null, null,
                TaxCategory.STANDARD, bd(ratePercent), List.of(), null);
    }

    private static AllowanceCharge allowance(String amount, TaxCategory category, String ratePercent) {
        return new AllowanceCharge(false, "Discount", null, bd(amount), null, null,
                category, ratePercent == null ? null : bd(ratePercent));
    }

    private static AllowanceCharge charge(String amount, TaxCategory category, String ratePercent) {
        return new AllowanceCharge(true, "Freight", null, bd(amount), null, null,
                category, ratePercent == null ? null : bd(ratePercent));
    }

    private static MonetaryTotals totals(BigDecimal lineExt, BigDecimal allowanceTotal, BigDecimal chargeTotal,
                                         BigDecimal taxExclusive, BigDecimal taxTotal, BigDecimal taxInclusive,
                                         BigDecimal prepaid, BigDecimal rounding, BigDecimal payable) {
        return new MonetaryTotals(lineExt, allowanceTotal, chargeTotal, taxExclusive, taxTotal,
                taxInclusive, prepaid, rounding, payable);
    }

    @Test
    void taxExclusiveSubtractsDocumentAllowancesAndAddsChargesFromDetail() {
        // Lines 600 + 400 = 1000; allowance 100, charge 50 -> net 950.
        // Tax 10% of 950 = 95; gross 1045; payable 1045 - 45 prepaid - 0.05 rounding = 999.95.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .addLineItem(line("1", "600.00", "10"))
                .addLineItem(line("2", "400.00", "10"))
                .addAllowanceCharge(allowance("100.00", TaxCategory.STANDARD, "10"))
                .addAllowanceCharge(charge("50.00", TaxCategory.STANDARD, "10"))
                .totals(totals(null, null, null, null, null, null, bd("45.00"), bd("-0.05"), null))
                .build();

        assertEquals(bd("100.00"), CodecUtils.effectiveAllowanceTotalAmount(invoice));
        assertEquals(bd("50.00"), CodecUtils.effectiveChargeTotalAmount(invoice));
        assertEquals(bd("1000.00"), CodecUtils.effectiveLineExtensionAmount(invoice));
        assertEquals(bd("950.00"), CodecUtils.effectiveTaxExclusiveAmount(invoice));
        assertEquals(bd("95.00"), CodecUtils.effectiveTaxTotalAmount(invoice));
        assertEquals(bd("1045.00"), CodecUtils.effectiveTaxInclusiveAmount(invoice));
        assertEquals(bd("999.95"), CodecUtils.effectivePayableAmount(invoice));

        List<TaxSubtotal> subtotals = CodecUtils.effectiveTaxSubtotals(invoice, new ArrayList<>());
        assertEquals(1, subtotals.size());
        assertEquals(bd("950.00"), subtotals.getFirst().taxableAmount());
        assertEquals(bd("95.00"), subtotals.getFirst().taxAmount());
    }

    @Test
    void taxExclusiveUsesDeclaredAllowanceAndChargeTotals() {
        // Declared line total 1000, allowance total 100, charge total 50 -> net 950,
        // even without allowance/charge detail.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .totals(totals(bd("1000.00"), bd("100.00"), bd("50.00"), null, null, null, null, null, null))
                .build();

        assertEquals(bd("950.00"), CodecUtils.effectiveTaxExclusiveAmount(invoice));
        assertEquals(bd("100.00"), CodecUtils.effectiveAllowanceTotalAmount(invoice));
        assertEquals(bd("50.00"), CodecUtils.effectiveChargeTotalAmount(invoice));
    }

    @Test
    void payableIncludesRoundingAmount() {
        // Gross 108.10 - prepaid 8.10 + rounding 0.05 = payable 100.05.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .totals(totals(null, null, null, bd("100.00"), bd("8.10"), bd("108.10"),
                        bd("8.10"), bd("0.05"), null))
                .build();

        assertEquals(bd("100.05"), CodecUtils.effectivePayableAmount(invoice));
    }

    @Test
    void taxInclusiveAndExclusiveDeriveBackwardsFromPayable() {
        // Payable 999.95 + prepaid 45 - rounding (-0.05) = gross 1045.00;
        // gross - tax 95 = net 950.00.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .totals(totals(null, null, null, null, bd("95.00"), null,
                        bd("45.00"), bd("-0.05"), bd("999.95")))
                .build();

        assertEquals(bd("1045.00"), CodecUtils.effectiveTaxInclusiveAmount(invoice));
        assertEquals(bd("950.00"), CodecUtils.effectiveTaxExclusiveAmount(invoice));
    }

    @Test
    void synthesizedSubtotalsAllocateAllowancesPerRateGroup() {
        // 1000 @10% and 500 @20%; allowance 100 @10% -> taxable 900/500,
        // tax 90 + 100 = 190; net 1400; gross 1590.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .addLineItem(line("1", "1000.00", "10"))
                .addLineItem(line("2", "500.00", "20"))
                .addAllowanceCharge(allowance("100.00", TaxCategory.STANDARD, "10"))
                .build();

        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        List<TaxSubtotal> subtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);

        assertEquals(2, subtotals.size());
        assertEquals(bd("900.00"), subtotals.get(0).taxableAmount());
        assertEquals(bd("90.00"), subtotals.get(0).taxAmount());
        assertEquals(bd("500.00"), subtotals.get(1).taxableAmount());
        assertEquals(bd("100.00"), subtotals.get(1).taxAmount());
        assertEquals(bd("1400.00"), CodecUtils.effectiveTaxExclusiveAmount(invoice));
        assertEquals(bd("190.00"), CodecUtils.effectiveTaxTotalAmount(invoice));
        assertEquals(bd("1590.00"), CodecUtils.effectiveTaxInclusiveAmount(invoice));
        assertTrue(diagnostics.stream().noneMatch(d -> d.code().equals("TAX_SUBTOTAL_ALLOWANCE_UNALLOCATED")));
    }

    @Test
    void unallocatableAllowanceWarnsInsteadOfSilentlyOverstatingTaxable() {
        // Two rate groups and an allowance without category/rate: it cannot be
        // allocated, so the taxable amounts stay at the line sums and a warning
        // says they may be overstated.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .addLineItem(line("1", "1000.00", "10"))
                .addLineItem(line("2", "500.00", "20"))
                .addAllowanceCharge(allowance("100.00", null, null))
                .build();

        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        List<TaxSubtotal> subtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);

        assertEquals(bd("1000.00"), subtotals.get(0).taxableAmount());
        assertEquals(bd("500.00"), subtotals.get(1).taxableAmount());
        assertTrue(diagnostics.stream().anyMatch(d -> d.code().equals("TAX_SUBTOTAL_ALLOWANCE_UNALLOCATED")));
    }

    @Test
    void allowanceWithoutCategoryAllocatesToSingleGroup() {
        // One group only: allowance 100 without category/rate still reduces the
        // taxable amount 1000 -> 900, tax 90.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .addLineItem(line("1", "1000.00", "10"))
                .addAllowanceCharge(allowance("100.00", null, null))
                .build();

        List<TaxSubtotal> subtotals = CodecUtils.effectiveTaxSubtotals(invoice, new ArrayList<>());

        assertEquals(1, subtotals.size());
        assertEquals(bd("900.00"), subtotals.getFirst().taxableAmount());
        assertEquals(bd("90.00"), subtotals.getFirst().taxAmount());
    }

    @Test
    void grossPayableOnlyIsWarnedWhenTreatedAsNet() {
        // Swiss QR-bill shape: only the payable amount is known. The synthesized
        // summary line and tax subtotal must warn that gross is treated as net
        // at 0% instead of doing it silently.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("QR-1")
                .totals(totals(null, null, null, null, null, null, null, null, bd("108.10")))
                .build();

        List<ConversionDiagnostic> lineDiagnostics = new ArrayList<>();
        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, lineDiagnostics);
        assertEquals(bd("108.10"), lines.getFirst().lineExtensionAmount());
        assertEquals(BigDecimal.ZERO, lines.getFirst().taxRatePercent());
        assertTrue(lineDiagnostics.stream().anyMatch(d -> d.code().equals("PAYABLE_AMOUNT_TREATED_AS_NET")));

        List<ConversionDiagnostic> subtotalDiagnostics = new ArrayList<>();
        List<TaxSubtotal> subtotals = CodecUtils.effectiveTaxSubtotals(invoice, subtotalDiagnostics);
        assertEquals(bd("108.10"), subtotals.getFirst().taxableAmount());
        assertTrue(subtotalDiagnostics.stream().anyMatch(d -> d.code().equals("PAYABLE_AMOUNT_TREATED_AS_NET")));
    }

    @Test
    void taxTotalFollowsBreakdownSumWhenBreakdownPresent() {
        // Header tax total 999.00 disagrees with the breakdown 81.00 + 19.00;
        // the derived header total must equal the breakdown sum (BR-CO-14).
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .addTaxSubtotal(new TaxSubtotal(bd("1000.00"), bd("81.00"), TaxCategory.STANDARD, bd("8.1"), null))
                .addTaxSubtotal(new TaxSubtotal(bd("100.00"), bd("19.00"), TaxCategory.STANDARD, bd("19"), null))
                .totals(totals(null, null, null, bd("1100.00"), bd("999.00"), null, null, null, null))
                .build();

        assertEquals(bd("100.00"), CodecUtils.effectiveTaxTotalAmount(invoice));
        assertEquals(bd("1200.00"), CodecUtils.effectiveTaxInclusiveAmount(invoice));
    }

    @Test
    void lineExtensionDerivesFromTaxExclusivePlusAllowancesMinusCharges() {
        // Net 950 + allowances 100 - charges 50 = line total 1000.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .totals(totals(null, bd("100.00"), bd("50.00"), bd("950.00"), null, null, null, null, null))
                .build();

        assertEquals(bd("1000.00"), CodecUtils.effectiveLineExtensionAmount(invoice));
    }

    @Test
    void allowanceAndChargeTotalsAreNullWhenAbsent() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .addLineItem(line("1", "100.00", "10"))
                .build();

        assertNull(CodecUtils.effectiveAllowanceTotalAmount(invoice));
        assertNull(CodecUtils.effectiveChargeTotalAmount(invoice));
        assertEquals(bd("100.00"), CodecUtils.effectiveTaxExclusiveAmount(invoice));
        assertEquals(bd("10.00"), CodecUtils.effectiveTaxTotalAmount(invoice));
        assertEquals(bd("110.00"), CodecUtils.effectivePayableAmount(invoice));
    }
}
