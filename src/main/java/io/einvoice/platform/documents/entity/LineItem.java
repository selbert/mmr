package io.einvoice.platform.documents.entity;

import java.math.BigDecimal;
import java.util.List;

/**
 * Invoice line item aligned with EN 16931 BG-25.
 */
public record LineItem(
        String id,
        String name,
        String description,
        BigDecimal quantity,
        String unitCode,
        BigDecimal unitPrice,
        BigDecimal priceBaseQuantity,
        BigDecimal lineExtensionAmount,
        String sellerItemId,
        String buyerItemId,
        String standardItemId,
        TaxCategory taxCategory,
        BigDecimal taxRatePercent,
        List<AllowanceCharge> allowancesCharges,
        String orderLineReference
) {
    public LineItem {
        allowancesCharges = allowancesCharges == null ? List.of() : List.copyOf(allowancesCharges);
        unitCode = (unitCode == null || unitCode.isBlank()) ? "C62" : unitCode;
        taxCategory = taxCategory == null ? TaxCategory.STANDARD : taxCategory;
    }
}
