package io.einvoice.platform.documents.entity;

import java.math.BigDecimal;

/**
 * EN 16931 BG-22 Document Totals.
 */
public record MonetaryTotals(
        BigDecimal lineExtensionAmount,
        BigDecimal allowanceTotalAmount,
        BigDecimal chargeTotalAmount,
        BigDecimal taxExclusiveAmount,
        BigDecimal taxTotalAmount,
        BigDecimal taxInclusiveAmount,
        BigDecimal prepaidAmount,
        BigDecimal roundingAmount,
        BigDecimal payableAmount
) {
}
