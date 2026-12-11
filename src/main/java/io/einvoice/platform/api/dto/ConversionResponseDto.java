package io.einvoice.platform.api.dto;

import io.einvoice.platform.model.BusinessDocument;
import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.spi.ConversionDiagnostic;

import java.util.List;

public record ConversionResponseDto(
        String sourceFormat,
        String targetFormat,
        DocumentType documentType,
        double detectionConfidence,
        String detectedSourceVersion,
        String outputMediaType,
        String suggestedFileName,
        String outputText,
        String outputBase64,
        boolean verified,
        long warningCount,
        List<ConversionDiagnostic> diagnostics,
        BusinessDocument canonicalDocument
) {
}
