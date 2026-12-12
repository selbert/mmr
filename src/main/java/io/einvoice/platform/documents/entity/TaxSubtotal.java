package io.einvoice.platform.documents.entity;

import java.math.BigDecimal;

public record TaxSubtotal(
        BigDecimal taxableAmount,
        BigDecimal taxAmount,
        TaxCategory category,
        BigDecimal ratePercent,
        String exemptionReason
) {
}
