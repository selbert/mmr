package io.einvoice.platform.formats.entity;


/**
 * Semantic capabilities supported by a format. Used by CapabilityLossAnalyzer to warn callers
 * when converting from a richer format to a more constrained target format (e.g. UBL -> Swiss QR-bill).
 */
public enum FormatCapability {
    LINE_ITEMS,
    TAX_BREAKDOWN,
    MULTIPLE_TAX_RATES,
    ALLOWANCES_CHARGES,
    PAYMENT_TERMS,
    PAYMENT_MEANS_CODE,
    BANK_ACCOUNT,
    QR_REFERENCE,
    BILLING_PERIOD,
    ORDER_REFERENCE,
    BUYER_REFERENCE,
    DELIVERY_PARTY,
    CREDIT_NOTE,
    ELECTRONIC_ADDRESS,
    NOTES
}
