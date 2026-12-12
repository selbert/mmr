package io.einvoice.platform.documents.entity;

import java.math.BigDecimal;

/**
 * Document- or line-level allowance (chargeIndicator=false) or charge/surcharge (chargeIndicator=true).
 */
public record AllowanceCharge(
        boolean chargeIndicator,
        String reason,
        String reasonCode,
        BigDecimal amount,
        BigDecimal baseAmount,
        BigDecimal multiplierPercent,
        TaxCategory taxCategory,
        BigDecimal taxRatePercent
) {
}
