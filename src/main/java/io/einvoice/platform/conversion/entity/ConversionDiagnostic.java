package io.einvoice.platform.conversion.entity;

/**
 * Structured diagnostic emitted during detection, parsing, validation, capability loss analysis, or serialization.
 */
public record ConversionDiagnostic(
        DiagnosticSeverity severity,
        String code,
        String fieldPath,
        String message
) {
    public static ConversionDiagnostic info(String code, String fieldPath, String message) {
        return new ConversionDiagnostic(DiagnosticSeverity.INFO, code, fieldPath, message);
    }

    public static ConversionDiagnostic warning(String code, String fieldPath, String message) {
        return new ConversionDiagnostic(DiagnosticSeverity.WARNING, code, fieldPath, message);
    }

    public static ConversionDiagnostic error(String code, String fieldPath, String message) {
        return new ConversionDiagnostic(DiagnosticSeverity.ERROR, code, fieldPath, message);
    }
}
