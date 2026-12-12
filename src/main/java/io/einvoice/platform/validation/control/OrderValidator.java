package io.einvoice.platform.validation.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.formats.entity.DocumentValidator;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Validator for CanonicalOrder.
 *
 * Severity policy matches {@link InvoiceValidator} (strict by default,
 * maintainer decision 2026-12-12): missing order number, invalid ISO-4217
 * currency, missing buyer/seller, empty lines, negative quantities or unit
 * prices, line arithmetic mismatches beyond rounding tolerance and negative
 * or inconsistent payable totals are ERRORs and block conversion unless the
 * caller explicitly opts into best-effort conversion
 * (failOnValidationError=false).
 */
@ApplicationScoped
public class OrderValidator implements DocumentValidator {

    private static final BigDecimal ROUNDING_TOLERANCE = new BigDecimal("0.05");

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
        if (!isValidIsoCurrency(order.currencyCode())) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_CURRENCY", "currencyCode",
                    "Currency code must be a valid ISO-4217 3-letter code, got: " + order.currencyCode()));
        }
        if (order.buyer() == null || order.buyer().name() == null || order.buyer().name().isBlank()) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_BUYER", "buyer.name", "Buyer party name is required."));
        }
        if (order.seller() == null || order.seller().name() == null || order.seller().name().isBlank()) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_SELLER", "seller.name", "Seller party name is required."));
        }
        validateLineItems(order, diagnostics);
        validateTotals(order, diagnostics);
        return diagnostics;
    }

    private void validateLineItems(CanonicalOrder order, List<ConversionDiagnostic> diagnostics) {
        List<OrderLineItem> lineItems = order.lineItems();
        if (lineItems == null || lineItems.isEmpty()) {
            diagnostics.add(ConversionDiagnostic.error("EMPTY_ORDER_LINES", "lineItems", "Order must contain at least one line item."));
            return;
        }
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < lineItems.size(); i++) {
            OrderLineItem item = lineItems.get(i);
            String path = "lineItems[" + i + "]";
            if (item == null) {
                diagnostics.add(ConversionDiagnostic.error("NULL_LINE_ITEM", path, "Order line item must not be null."));
                continue;
            }
            if (item.id() != null && !item.id().isBlank() && !seenIds.add(item.id().trim())) {
                diagnostics.add(ConversionDiagnostic.error("DUPLICATE_LINE_ID", path + ".id",
                        "Duplicate order line item ID '" + item.id() + "'."));
            }
            if (item.name() == null || item.name().isBlank()) {
                diagnostics.add(ConversionDiagnostic.error("MISSING_LINE_NAME", path + ".name",
                        "Order line item name is required."));
            }
            if (item.quantity() == null) {
                diagnostics.add(ConversionDiagnostic.error("MISSING_LINE_QUANTITY", path + ".quantity",
                        "Order line item quantity is required."));
            } else if (item.quantity().compareTo(BigDecimal.ZERO) < 0) {
                diagnostics.add(ConversionDiagnostic.error("NEGATIVE_LINE_QUANTITY", path + ".quantity",
                        "Order line item quantity cannot be negative: " + item.quantity()));
            }
            if (item.unitPrice() != null && item.unitPrice().compareTo(BigDecimal.ZERO) < 0) {
                diagnostics.add(ConversionDiagnostic.error("NEGATIVE_UNIT_PRICE", path + ".unitPrice",
                        "Order line item unit price cannot be negative: " + item.unitPrice()));
            }
            if (item.lineExtensionAmount() != null && item.quantity() != null && item.unitPrice() != null) {
                BigDecimal expected = item.quantity().multiply(item.unitPrice())
                        .setScale(2, RoundingMode.HALF_UP);
                if (expected.subtract(item.lineExtensionAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                    diagnostics.add(ConversionDiagnostic.error("LINE_AMOUNT_MISMATCH", path + ".lineExtensionAmount",
                            "Order line net amount (" + item.lineExtensionAmount()
                                    + ") differs from quantity * unitPrice (" + expected + ")."));
                }
            }
        }
    }

    private void validateTotals(CanonicalOrder order, List<ConversionDiagnostic> diagnostics) {
        MonetaryTotals totals = order.totals();
        if (totals == null) {
            return;
        }
        if (totals.payableAmount() != null && totals.payableAmount().compareTo(BigDecimal.ZERO) < 0) {
            diagnostics.add(ConversionDiagnostic.error("NEGATIVE_PAYABLE_AMOUNT", "totals.payableAmount",
                    "Order payable amount (" + totals.payableAmount() + ") is negative."));
        }
        List<OrderLineItem> lineItems = order.lineItems() == null ? List.of() : order.lineItems();
        if (!lineItems.isEmpty() && totals.lineExtensionAmount() != null) {
            BigDecimal sumLines = lineItems.stream()
                    .filter(item -> item != null)
                    .map(OrderLineItem::lineExtensionAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sumLines.subtract(totals.lineExtensionAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("LINE_TOTAL_MISMATCH", "totals.lineExtensionAmount",
                        "Sum of order line net amounts (" + sumLines + ") differs from declared lineExtensionAmount ("
                                + totals.lineExtensionAmount() + ")."));
            }
        }
        if (totals.taxInclusiveAmount() != null && totals.payableAmount() != null) {
            BigDecimal prepaid = totals.prepaidAmount() != null ? totals.prepaidAmount() : BigDecimal.ZERO;
            BigDecimal rounding = totals.roundingAmount() != null ? totals.roundingAmount() : BigDecimal.ZERO;
            BigDecimal expectedPayable = totals.taxInclusiveAmount().subtract(prepaid).add(rounding);
            if (expectedPayable.subtract(totals.payableAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("PAYABLE_AMOUNT_MISMATCH", "totals.payableAmount",
                        "taxInclusiveAmount - prepaid + rounding (" + expectedPayable
                                + ") differs from payableAmount (" + totals.payableAmount() + ")."));
            }
        }
    }

    private static boolean isValidIsoCurrency(String code) {
        if (code == null || !code.matches("[A-Z]{3}")) {
            return false;
        }
        try {
            Currency.getInstance(code);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
