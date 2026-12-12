package io.einvoice.platform.conversion.entity;

import java.util.List;

public record SerializeResult(
        byte[] content,
        String mediaType,
        String fileExtension,
        List<ConversionDiagnostic> diagnostics
) {
    public SerializeResult {
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
