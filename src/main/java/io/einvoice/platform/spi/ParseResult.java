package io.einvoice.platform.spi;

import io.einvoice.platform.model.BusinessDocument;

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
