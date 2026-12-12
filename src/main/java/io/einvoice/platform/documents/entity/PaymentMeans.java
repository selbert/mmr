package io.einvoice.platform.documents.entity;

/**
 * Payment instructions (SEPA credit transfer, Swiss QR-bill QRR/SCOR/NON, ESR, etc.).
 */
public record PaymentMeans(
        String paymentMeansCode,
        String paymentReference,
        String referenceType,
        BankAccount bankAccount,
        String remittanceInformation
) {
    public static final String CODE_CREDIT_TRANSFER = "30";
    public static final String CODE_PAYMENT_TO_BANK_ACCOUNT = "42";
    public static final String CODE_SEPA_CREDIT_TRANSFER = "58";

    public static final String REF_TYPE_QRR = "QRR";
    public static final String REF_TYPE_SCOR = "SCOR";
    public static final String REF_TYPE_NON = "NON";
}
