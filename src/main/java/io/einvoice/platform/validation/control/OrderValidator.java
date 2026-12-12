package io.einvoice.platform.validation.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.formats.entity.DocumentValidator;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.ArrayList;
import java.util.List;

/**
 * Validator for CanonicalOrder, illustrating how new document types plug cleanly into the platform.
 */
@ApplicationScoped
public class OrderValidator implements DocumentValidator {

    @Override
    public DocumentType supportedDocumentType() {
        return DocumentType.ORDER;
    }

    @Override
    public List<ConversionDiagnostic> validate(BusinessDocument document) {
        if (!(document instanceof CanonicalOrder order)) {
            return List.of(ConversionDiagnostic.error("INVALID_DOC_TYPE", "$", "Expected CanonicalOrder"));
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        if (order.documentNumber() == null || order.documentNumber().isBlank()) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_ORDER_NUMBER", "documentNumber", "Order number is required."));
        }
        if (order.currencyCode() == null || !order.currencyCode().matches("[A-Z]{3}")) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_CURRENCY", "currencyCode", "Currency code must be a 3-letter ISO-4217 code."));
        }
        if (order.buyer() == null || order.buyer().name() == null || order.buyer().name().isBlank()) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_BUYER", "buyer.name", "Buyer party name is required."));
        }
        if (order.seller() == null || order.seller().name() == null || order.seller().name().isBlank()) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_SELLER", "seller.name", "Seller party name is required."));
        }
        if (order.lineItems().isEmpty()) {
            diagnostics.add(ConversionDiagnostic.error("EMPTY_ORDER_LINES", "lineItems", "Order must contain at least one line item."));
        }
        return diagnostics;
    }
}
