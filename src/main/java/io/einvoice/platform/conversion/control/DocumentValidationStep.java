package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.ValidationReport;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.formats.entity.DocumentValidator;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;

/**
 * Dedicated pipeline step that executes all registered DocumentValidators for a BusinessDocument
 * and can enforce a strict validation gate prior to conversion.
 */
@ApplicationScoped
public class DocumentValidationStep {

    @Inject
    FormatRegistry registry;

    public ValidationReport validate(BusinessDocument document) {
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        for (DocumentValidator validator : registry.validatorsFor(document.documentType())) {
            diagnostics.addAll(validator.validate(document));
        }
        return ValidationReport.from(diagnostics);
    }

    /**
     * Executes validation and throws a structured 422 ConversionException if any ERROR-severity
     * attribute violations are detected.
     */
    public ValidationReport validateAndEnforce(BusinessDocument document, List<ConversionDiagnostic> priorDiagnostics) {
        ValidationReport report = validate(document);
        if (!report.valid()) {
            List<ConversionDiagnostic> combined = new ArrayList<>();
            if (priorDiagnostics != null) {
                combined.addAll(priorDiagnostics);
            }
            combined.addAll(report.diagnostics());
            String summary = report.errors().stream()
                    .map(d -> d.fieldPath() + " [" + d.code() + "]: " + d.message())
                    .limit(3)
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("Document attribute validation failed");
            throw new ConversionException(422, "VALIDATION_FAILED",
                    "Document failed attribute validation with " + report.errorCount() + " error(s): " + summary,
                    combined);
        }
        return report;
    }
}
