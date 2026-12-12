package io.einvoice.platform.documents.entity;

/**
 * Tax registration identifier (e.g. scheme="VAT", id="CHE-123.456.789 MWST" or "DE123456789").
 */
public record TaxRegistration(
        String scheme,
        String id
) {
    public static TaxRegistration vat(String vatId) {
        return new TaxRegistration("VAT", vatId);
    }
}
