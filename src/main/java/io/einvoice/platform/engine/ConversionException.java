package io.einvoice.platform.engine;

import io.einvoice.platform.spi.ConversionDiagnostic;

import java.util.List;

/**
 * Domain exception raised when detection, parsing, validation, or conversion cannot complete.
 */
public class ConversionException extends RuntimeException {

    private final int httpStatus;
    private final String errorCode;
    private final List<ConversionDiagnostic> diagnostics;

    public ConversionException(int httpStatus, String errorCode, String message) {
        this(httpStatus, errorCode, message, List.of(), null);
    }

    public ConversionException(int httpStatus, String errorCode, String message, List<ConversionDiagnostic> diagnostics) {
        this(httpStatus, errorCode, message, diagnostics, null);
    }

    public ConversionException(int httpStatus, String errorCode, String message, List<ConversionDiagnostic> diagnostics, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
        this.diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String errorCode() {
        return errorCode;
    }

    public List<ConversionDiagnostic> diagnostics() {
        return diagnostics;
    }
}
