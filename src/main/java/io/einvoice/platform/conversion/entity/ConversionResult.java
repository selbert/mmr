package io.einvoice.platform.conversion.entity;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.formats.entity.FormatId;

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
        return errorCount() > 0;
    }

    public long errorCount() {
        return diagnostics.stream().filter(d -> d.severity() == DiagnosticSeverity.ERROR).count();
    }

    public long warningCount() {
        return diagnostics.stream().filter(d -> d.severity() == DiagnosticSeverity.WARNING).count();
    }
}
