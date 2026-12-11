package io.einvoice.platform.model;

import io.einvoice.platform.model.common.DocumentReference;
import io.einvoice.platform.model.common.MonetaryTotals;
import io.einvoice.platform.model.common.OrderLineItem;
import io.einvoice.platform.model.common.Party;

import java.time.LocalDate;
import java.util.List;

/**
 * First-class canonical Order representation demonstrating how the platform extends beyond invoices
 * (e.g. UBL 2.1 Order / Peppol Order, SAP IDoc ORDERS05, UN/EDIFACT ORDERS, openTRANS ORDER)
 * while reusing shared Party, Address, MonetaryTotals, and SPI/Engine infrastructure.
 */
public record CanonicalOrder(
        String documentNumber,
        LocalDate issueDate,
        LocalDate requestedDeliveryDate,
        String currencyCode,
        String buyerReference,
        String contractReference,
        Party buyer,
        Party seller,
        Party deliveryParty,
        List<OrderLineItem> lineItems,
        MonetaryTotals totals,
        List<String> notes,
        List<DocumentReference> additionalReferences
) implements BusinessDocument {

    public CanonicalOrder {
        lineItems = lineItems == null ? List.of() : List.copyOf(lineItems);
        notes = notes == null ? List.of() : List.copyOf(notes);
        additionalReferences = additionalReferences == null ? List.of() : List.copyOf(additionalReferences);
    }

    @Override
    public DocumentType documentType() {
        return DocumentType.ORDER;
    }
}
