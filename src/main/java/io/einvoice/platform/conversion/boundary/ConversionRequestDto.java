package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.documents.entity.DocumentType;

/**
 * JSON request body for /api/v1/documents/convert/detailed.
 * Provide either plain UTF-8 {@code content} or {@code contentBase64}.
 * Set {@code failOnValidationError} to {@code false} to attempt best-effort conversion even if attribute validation reports ERRORs.
 */
public record ConversionRequestDto(
        String content,
        String contentBase64,
        String targetFormat,
        String sourceFormat,
        DocumentType documentType,
        String fileName,
        Boolean failOnValidationError
) {
    public ConversionRequestDto(String content, String contentBase64, String targetFormat,
                                String sourceFormat, DocumentType documentType, String fileName) {
        this(content, contentBase64, targetFormat, sourceFormat, documentType, fileName, null);
    }

    public boolean shouldFailOnValidationError() {
        return failOnValidationError == null || failOnValidationError;
    }
}
