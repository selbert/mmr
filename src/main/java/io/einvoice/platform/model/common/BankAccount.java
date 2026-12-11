package io.einvoice.platform.model.common;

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
