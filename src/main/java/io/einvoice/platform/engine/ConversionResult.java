package io.einvoice.platform.engine;

import io.einvoice.platform.model.BusinessDocument;
import io.einvoice.platform.model.DocumentType;
import io.einvoice.platform.spi.ConversionDiagnostic;
import io.einvoice.platform.spi.DiagnosticSeverity;
import io.einvoice.platform.spi.FormatId;

import java.util.List;

public record ConversionResult(
        FormatId sourceFormat,
        FormatId targetFormat,
        DocumentType documentType,
        double detectionConfidence,
        String detectedSourceVersion,
        byte[] outputContent,
        String outputMediaType,
        String suggestedFileName,
        BusinessDocument canonicalDocument,
        boolean verified,
        List<ConversionDiagnostic> diagnostics
) {
    public ConversionResult {
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == DiagnosticSeverity.ERROR);
    }

    public long warningCount() {
        return diagnostics.stream().filter(d -> d.severity() == DiagnosticSeverity.WARNING).count();
    }
}
