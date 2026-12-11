package io.einvoice.platform.api.dto;

import io.einvoice.platform.model.BusinessDocument;
import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.spi.ConversionDiagnostic;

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
