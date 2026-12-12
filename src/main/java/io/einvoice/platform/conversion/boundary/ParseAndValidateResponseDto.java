package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;

import java.util.List;

public record ParseAndValidateResponseDto(
        boolean valid,
        String sourceFormat,
        DocumentType documentType,
        double detectionConfidence,
        String detectedVersion,
        long errorCount,
        long warningCount,
        List<ConversionDiagnostic> diagnostics,
        BusinessDocument canonicalDocument
) {
}
