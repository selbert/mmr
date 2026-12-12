package io.einvoice.platform.documents.entity;

import java.time.LocalDate;

/**
 * Sealed root type for all canonical business documents handled by the platform.
 * Adding new business documents (e.g. DespatchAdvice) extends this sealed hierarchy.
 */
public sealed interface BusinessDocument permits CanonicalInvoice, CanonicalOrder {

    DocumentType documentType();

    String documentNumber();

    LocalDate issueDate();

    String currencyCode();
}
