package io.einvoice.platform.documents.entity;

/**
 * UNTDID 1001 invoice type codes aligned with EN 16931.
 */
public enum InvoiceTypeCode {
    COMMERCIAL_INVOICE("380", "Commercial Invoice"),
    CREDIT_NOTE("381", "Credit Note"),
    DEBIT_NOTE("383", "Debit Note"),
    CORRECTED_INVOICE("384", "Corrected Invoice"),
    PREPAYMENT_INVOICE("386", "Prepayment Invoice"),
    SELF_BILLED_INVOICE("389", "Self-Billed Invoice");

    private final String unCode;
    private final String description;

    InvoiceTypeCode(String unCode, String description) {
        this.unCode = unCode;
        this.description = description;
    }

    public String unCode() {
        return unCode;
    }

    public String description() {
        return description;
    }

    public static InvoiceTypeCode fromUnCode(String code) {
        if (code == null || code.isBlank()) {
            return COMMERCIAL_INVOICE;
        }
        String normalized = code.trim();
        for (InvoiceTypeCode value : values()) {
            if (value.unCode.equals(normalized)) {
                return value;
            }
        }
        return switch (normalized.toUpperCase()) {
            case "CRME", "CREDIT", "CREDITNOTE", "CREDIT_NOTE", "GUTSCHRIFT" -> CREDIT_NOTE;
            case "DEBIT", "DEBITNOTE", "DEBIT_NOTE" -> DEBIT_NOTE;
            default -> COMMERCIAL_INVOICE;
        };
    }
}
