package io.einvoice.platform.documents.entity;

public record BankAccount(
        String iban,
        String bic,
        String accountName,
        String bankName
) {
    public String normalizedIban() {
        return iban == null ? null : iban.replaceAll("\\s+", "").toUpperCase();
    }
}
