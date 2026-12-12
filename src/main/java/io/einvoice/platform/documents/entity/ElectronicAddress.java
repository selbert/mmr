package io.einvoice.platform.documents.entity;

/**
 * Electronic routing address (EAS / ISO 6523 scheme + value, e.g. 0088 for GLN, 9927 for Swiss UID, EM for email).
 */
public record ElectronicAddress(
        String scheme,
        String value
) {
}
