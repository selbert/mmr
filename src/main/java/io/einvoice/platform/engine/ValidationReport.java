package io.einvoice.platform.engine;

import io.einvoice.platform.spi.ConversionDiagnostic;
import io.einvoice.platform.spi.DiagnosticSeverity;

import java.util.List;

/**
 * Structured outcome produced by the DocumentValidationStep.
 */
public record ValidationReport(
        boolean valid,
        long errorCount,
        long warningCount,
        long infoCount,
        List<ConversionDiagnostic> diagnostics
) {
    public ValidationReport {
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }

    public static ValidationReport from(List<ConversionDiagnostic> diagnostics) {
        List<ConversionDiagnostic> list = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        long errors = list.stream().filter(d -> d.severity() == DiagnosticSeverity.ERROR).count();
        long warnings = list.stream().filter(d -> d.severity() == DiagnosticSeverity.WARNING).count();
        long infos = list.stream().filter(d -> d.severity() == DiagnosticSeverity.INFO).count();
        return new ValidationReport(errors == 0, errors, warnings, infos, list);
    }

    public List<ConversionDiagnostic> errors() {
        return diagnostics.stream()
                .filter(d -> d.severity() == DiagnosticSeverity.ERROR)
                .toList();
    }
}
