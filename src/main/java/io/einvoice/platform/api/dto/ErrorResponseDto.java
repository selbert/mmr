package io.einvoice.platform.api.dto;

import io.einvoice.platform.spi.ConversionDiagnostic;

import java.util.List;

public record ErrorResponseDto(
        int status,
        String errorCode,
        String message,
        List<ConversionDiagnostic> diagnostics
) {
}
