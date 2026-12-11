package io.einvoice.platform.model;

/**
 * Supported business document categories in the platform.
 * Designed so new document types (e.g. DESPATCH_ADVICE, ORDER_RESPONSE) can be added cleanly.
 */
public enum DocumentType {
    INVOICE,
    ORDER
}
