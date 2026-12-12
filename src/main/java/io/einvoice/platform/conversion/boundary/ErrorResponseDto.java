package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionDiagnostic;

import java.util.List;

public record ErrorResponseDto(
        int status,
        String errorCode,
        String message,
        List<ConversionDiagnostic> diagnostics
) {
}
