package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.ConversionResult;
import io.einvoice.platform.conversion.entity.ValidationReport;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatId;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Central hub orchestrating:
 * 1. Format auto-detection (or explicit sourceFormat override)
 * 2. Parsing into the canonical BusinessDocument
 * 3. Pre-conversion attribute validation step (with optional strict fail-fast gate)
 * 4. Target capability loss analysis
 * 5. Serialization into the target format
 * 6. Post-conversion attribute verification step
 */
@ApplicationScoped
public class ConversionEngine {

    private static final Logger LOG = Logger.getLogger(ConversionEngine.class);

    @Inject
    FormatRegistry registry;

    @Inject
    FormatDetector detectionService;

    @Inject
    DocumentValidationStep validationStep;

    @Inject
    CapabilityLossAnalyzer lossAnalyzer;

    @Inject
    PostConversionAttributeVerifier outputVerifier;

    public record ParsedDocumentOutcome(
            FormatId sourceFormat,
            DocumentType documentType,
            double detectionConfidence,
            String detectedVersion,
            BusinessDocument document,
            ValidationReport validationReport,
            List<ConversionDiagnostic> diagnostics
    ) {
    }

    public ParsedDocumentOutcome parseAndValidate(byte[] rawContent, FormatId explicitSourceFormat,
                                                  DocumentType explicitDocumentType, String fileNameHint) {
        if (rawContent == null || rawContent.length == 0) {
            throw new ConversionException(400, "EMPTY_PAYLOAD", "Input document payload is empty");
        }

        FormatId sourceFormat;
        DocumentType documentType;
        double confidence;
        String detectedVersion = null;

        if (explicitSourceFormat != null) {
            FormatCodec sourceCodec = registry.requireCodec(explicitSourceFormat);
            sourceFormat = sourceCodec.descriptor().id();
            // Sniff once (also surfaces XML limit/DOCTYPE rejections) and
            // report how well the payload actually matches the asserted
            // format instead of claiming confidence 1.0 unconditionally.
            // No sniff match means "user-asserted, unverified": 0.5, and
            // parsing below remains the authority.
            DetectionResult hint = detectionService.detect(rawContent, fileNameHint)
                    .candidates().stream()
                    .filter(c -> c.formatId().equals(sourceFormat))
                    .findFirst()
                    .orElse(null);
            documentType = explicitDocumentType != null ? explicitDocumentType
                    : (hint != null && hint.documentType() != null ? hint.documentType()
                    : sourceCodec.descriptor().supportedDocumentTypes().iterator().next());
            confidence = hint != null ? hint.confidence() : 0.5;
            detectedVersion = hint != null ? hint.detectedVersion() : null;
        } else {
            DetectionResult detected = detectionService.detectOrThrow(rawContent, fileNameHint);
            sourceFormat = detected.formatId();
            documentType = explicitDocumentType != null ? explicitDocumentType : detected.documentType();
            confidence = detected.confidence();
            detectedVersion = detected.detectedVersion();
        }

        FormatCodec sourceCodec = registry.requireCodec(sourceFormat);
        if (!sourceCodec.descriptor().supports(documentType)) {
            throw new ConversionException(400, "UNSUPPORTED_DOCUMENT_TYPE",
                    "Source format " + sourceFormat + " does not support document type " + documentType);
        }

        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        ParseResult<? extends BusinessDocument> parseResult;
        try {
            parseResult = sourceCodec.parse(rawContent, documentType);
        } catch (ConversionException ce) {
            throw ce;
        } catch (Exception e) {
            // Do not embed e.getMessage(): parser messages are not curated
            // for clients and may leak internals. Cause kept for logging.
            throw new ConversionException(422, "PARSE_ERROR",
                    "Failed to parse input as " + sourceFormat, diagnostics, e);
        }

        diagnostics.addAll(parseResult.diagnostics());
        BusinessDocument canonical = parseResult.document();
        String version = parseResult.detectedVersion() != null ? parseResult.detectedVersion() : detectedVersion;

        ValidationReport validationReport = validationStep.validate(canonical);
        diagnostics.addAll(validationReport.diagnostics());

        return new ParsedDocumentOutcome(
                sourceFormat, documentType, confidence, version, canonical, validationReport, diagnostics);
    }

    public ConversionResult convert(byte[] rawContent, FormatId targetFormat,
                                    FormatId explicitSourceFormat, DocumentType explicitDocumentType,
                                    String fileNameHint) {
        return convert(rawContent, targetFormat, explicitSourceFormat, explicitDocumentType, fileNameHint, true);
    }

    public ConversionResult convert(byte[] rawContent, FormatId targetFormat,
                                    FormatId explicitSourceFormat, DocumentType explicitDocumentType,
                                    String fileNameHint, boolean failOnValidationError) {
        if (targetFormat == null) {
            throw new ConversionException(400, "MISSING_TARGET_FORMAT", "targetFormat parameter is required");
        }
        FormatCodec targetCodec = registry.requireCodec(targetFormat);

        ParsedDocumentOutcome parsed = parseAndValidate(rawContent, explicitSourceFormat, explicitDocumentType, fileNameHint);

        if (!targetCodec.descriptor().supports(parsed.documentType())) {
            throw new ConversionException(400, "TARGET_UNSUPPORTED_DOCUMENT_TYPE",
                    "Target format " + targetFormat + " does not support document type " + parsed.documentType());
        }

        // Strict pre-conversion gate (maintainer decision 2026-12-12): any
        // ERROR diagnostic from parsing OR attribute validation blocks
        // conversion with 422 unless the caller explicitly opted into
        // best-effort conversion (failOnValidationError=false).
        // parseAndValidate() already ran the validators once, so reuse its
        // combined parse + validation diagnostics directly.
        List<ConversionDiagnostic> gateErrors = parsed.diagnostics().stream()
                .filter(d -> d.severity() == io.einvoice.platform.conversion.entity.DiagnosticSeverity.ERROR)
                .toList();
        if (failOnValidationError && !gateErrors.isEmpty()) {
            String summary = gateErrors.stream()
                    .map(d -> d.fieldPath() + " [" + d.code() + "]: " + d.message())
                    .limit(3)
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("Document attribute validation failed");
            throw new ConversionException(422, "VALIDATION_FAILED",
                    "Document failed strict validation with " + gateErrors.size() + " error(s): " + summary,
                    parsed.diagnostics());
        }

        List<ConversionDiagnostic> allDiagnostics = new ArrayList<>(parsed.diagnostics());
        allDiagnostics.addAll(lossAnalyzer.analyze(parsed.document(), targetCodec.descriptor()));

        SerializeResult serialized;
        try {
            serialized = targetCodec.serialize(parsed.document());
        } catch (ConversionException ce) {
            throw ce;
        } catch (Exception e) {
            throw new ConversionException(500, "SERIALIZATION_ERROR",
                    "Failed to serialize document into " + targetFormat, allDiagnostics, e);
        }
        allDiagnostics.addAll(serialized.diagnostics());

        // Post-conversion attribute verification step
        PostConversionAttributeVerifier.VerificationOutcome verification =
                outputVerifier.verify(parsed.document(), serialized.content(), targetCodec, allDiagnostics);
        allDiagnostics.addAll(verification.diagnostics());

        String baseName = sanitizeFileName(parsed.document().documentNumber());
        String ext = serialized.fileExtension() != null ? serialized.fileExtension() : targetCodec.descriptor().defaultFileExtension();
        String suggestedFileName = baseName + "-" + targetFormat.value().toLowerCase() + "." + ext;

        LOG.debugf("Converted %s (%s) -> %s (%d bytes, verified=%s, %d diagnostics)",
                parsed.sourceFormat(), parsed.documentType(), targetFormat,
                serialized.content().length, verification.verified(), allDiagnostics.size());

        return new ConversionResult(
                parsed.sourceFormat(),
                targetFormat,
                parsed.documentType(),
                parsed.detectionConfidence(),
                parsed.detectedVersion(),
                serialized.content(),
                serialized.mediaType(),
                suggestedFileName,
                parsed.document(),
                verification.verified(),
                allDiagnostics
        );
    }

    private static String sanitizeFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "document";
        }
        String sanitized = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        return sanitized.isBlank() ? "document" : sanitized;
    }
}
