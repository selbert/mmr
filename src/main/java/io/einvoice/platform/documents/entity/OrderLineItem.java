package io.einvoice.platform.documents.entity;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Order line item for the CanonicalOrder extension point (UBL Order, EDIFACT ORDERS, SAP IDoc ORDERS05).
 */
public record OrderLineItem(
        String id,
        String name,
        String description,
        BigDecimal quantity,
        String unitCode,
        BigDecimal unitPrice,
        BigDecimal lineExtensionAmount,
        String sellerItemId,
        String buyerItemId,
        String standardItemId,
        LocalDate requestedDeliveryDate
) {
    public OrderLineItem {
        unitCode = (unitCode == null || unitCode.isBlank()) ? "C62" : unitCode;
    }
}
