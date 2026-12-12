package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;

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
        long errorCount,
        long warningCount,
        List<ConversionDiagnostic> diagnostics,
        BusinessDocument canonicalDocument
) {
}
