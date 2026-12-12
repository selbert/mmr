package io.einvoice.platform.conversion.entity;

import io.einvoice.platform.documents.entity.BusinessDocument;

import java.util.List;

public record ParseResult<T extends BusinessDocument>(
        T document,
        String detectedVersion,
        List<ConversionDiagnostic> diagnostics
) {
    public ParseResult {
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
