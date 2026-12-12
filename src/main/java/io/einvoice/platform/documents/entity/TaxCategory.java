package io.einvoice.platform.documents.entity;

/**
 * UNCL5305 duty or tax category codes used across EN 16931, UBL, CII, and EDIFACT.
 */
public enum TaxCategory {
    STANDARD("S"),
    ZERO_RATED("Z"),
    EXEMPT("E"),
    REVERSE_CHARGE("AE"),
    INTRA_COMMUNITY("K"),
    EXPORT("G"),
    OUTSIDE_SCOPE("O");

    private final String code;

    TaxCategory(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static TaxCategory fromCode(String code) {
        if (code == null || code.isBlank()) {
            return STANDARD;
        }
        String normalized = code.trim().toUpperCase();
        for (TaxCategory category : values()) {
            if (category.code.equals(normalized) || category.name().equals(normalized)) {
                return category;
            }
        }
        return STANDARD;
    }
}
