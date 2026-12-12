package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.control.ConversionEngine;
import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.ConversionResult;
import io.einvoice.platform.conversion.control.FormatDetector;
import io.einvoice.platform.conversion.control.FormatRegistry;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import io.einvoice.platform.formats.entity.FormatId;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

/**
 * REST API for automatic format detection, canonical parsing, attribute validation, and cross-format conversion.
 */
@Path("/api/v1/documents")
@Tag(name = "Document Conversion", description = "Auto-detect, parse, validate, and convert e-invoices and business documents")
public class ConversionResource {

    @Inject
    FormatRegistry registry;

    @Inject
    FormatDetector detectionService;

    @Inject
    ConversionEngine engine;

    /** Maximum allowed document payload size; oversized payloads are rejected with HTTP 413. */
    @Inject
    @ConfigProperty(name = "app.max-payload-bytes", defaultValue = "10485760")
    long maxPayloadBytes;

    @GET
    @Path("/formats")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "List all registered formats and their capabilities")
    public List<FormatInfoDto> listFormats(
            @QueryParam("documentType")
            @Parameter(description = "Optional filter by document type (INVOICE, ORDER)")
            DocumentType documentType
    ) {
        return registry.allDescriptors().stream()
                .filter(d -> documentType == null || d.supports(documentType))
                .map(FormatInfoDto::from)
                .toList();
    }

    @POST
    @Path("/detect")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Automatically detect the format and document type of an incoming payload")
    public DetectionResponseDto detect(
            byte[] payload,
            @QueryParam("fileName")
            @Parameter(description = "Optional original file name hint")
            String fileName
    ) {
        PayloadSizeLimit.check(payload, maxPayloadBytes);
        FormatDetector.DetectionOutcome outcome = detectionService.detect(payload, fileName);
        DetectionResult best = outcome.bestMatch();
        List<DetectionResponseDto.CandidateDto> candidates = outcome.candidates().stream()
                .map(DetectionResponseDto.CandidateDto::from)
                .toList();

        if (!outcome.detected() || best == null) {
            return new DetectionResponseDto(false, null, null, 0.0, null,
                    "No format matched with sufficient confidence", candidates);
        }
        return new DetectionResponseDto(
                true,
                best.formatId().value(),
                best.documentType(),
                best.confidence(),
                best.detectedVersion(),
                best.reason(),
                candidates
        );
    }

    @POST
    @Path("/parse")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Auto-detect and parse an incoming document into the canonical model with attribute validation diagnostics")
    public ParseAndValidateResponseDto parse(
            byte[] payload,
            @QueryParam("sourceFormat") @Parameter(description = "Optional explicit source format override") String sourceFormat,
            @QueryParam("documentType") @Parameter(description = "Optional explicit document type override") DocumentType documentType,
            @QueryParam("fileName") String fileName
    ) {
        PayloadSizeLimit.check(payload, maxPayloadBytes);
        FormatId explicitSource = sourceFormat != null && !sourceFormat.isBlank() ? FormatId.parse(sourceFormat) : null;
        ConversionEngine.ParsedDocumentOutcome outcome = engine.parseAndValidate(payload, explicitSource, documentType, fileName);
        long errors = outcome.diagnostics().stream().filter(d -> d.severity() == DiagnosticSeverity.ERROR).count();
        long warnings = outcome.diagnostics().stream().filter(d -> d.severity() == DiagnosticSeverity.WARNING).count();
        return new ParseAndValidateResponseDto(
                errors == 0,
                outcome.sourceFormat().value(),
                outcome.documentType(),
                outcome.detectionConfidence(),
                outcome.detectedVersion(),
                errors,
                warnings,
                outcome.diagnostics(),
                outcome.document()
        );
    }

    @POST
    @Path("/validate")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Validate all document attributes and return structured diagnostics")
    public ParseAndValidateResponseDto validate(
            byte[] payload,
            @QueryParam("sourceFormat") String sourceFormat,
            @QueryParam("documentType") DocumentType documentType,
            @QueryParam("fileName") String fileName
    ) {
        return parse(payload, sourceFormat, documentType, fileName);
    }

    @POST
    @Path("/convert")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.WILDCARD)
    @Operation(summary = "Validate and convert an incoming document directly into the target format")
    public Response convertRaw(
            byte[] payload,
            @QueryParam("targetFormat")
            @Parameter(description = "Target format ID or alias (e.g. UBL_21, YELLOWBILL_3, YELLOWBILL_2, ZUGFERD_CII, SAP_IDOC_INVOIC, UNEDIFACT_INVOIC, SWISS_QR_BILL)", required = true)
            String targetFormat,
            @QueryParam("sourceFormat")
            @Parameter(description = "Optional explicit source format; if omitted, format is automatically detected")
            String sourceFormat,
            @QueryParam("documentType") DocumentType documentType,
            @QueryParam("fileName") String fileName,
            @QueryParam("failOnValidationError") @DefaultValue("true")
            @Parameter(description = "Strict validation is the default: reject conversion with HTTP 422 when parse or attribute validation reports ERROR diagnostics; set false only for explicit best-effort conversion")
            boolean failOnValidationError
    ) {
        if (targetFormat == null || targetFormat.isBlank()) {
            throw new ConversionException(400, "MISSING_TARGET_FORMAT", "Query parameter 'targetFormat' is required");
        }
        PayloadSizeLimit.check(payload, maxPayloadBytes);
        FormatId targetId = FormatId.parse(targetFormat);
        FormatId sourceId = sourceFormat != null && !sourceFormat.isBlank() ? FormatId.parse(sourceFormat) : null;

        ConversionResult result = engine.convert(payload, targetId, sourceId, documentType, fileName, failOnValidationError);
        return Response.ok(result.outputContent(), result.outputMediaType())
                .header("Content-Disposition", "attachment; filename=\"" + result.suggestedFileName() + "\"")
                .header("X-Source-Format", result.sourceFormat().value())
                .header("X-Target-Format", result.targetFormat().value())
                .header("X-Document-Type", result.documentType().name())
                .header("X-Detection-Confidence", String.format(java.util.Locale.ROOT, "%.2f", result.detectionConfidence()))
                .header("X-Conversion-Verified", String.valueOf(result.verified()))
                .header("X-Conversion-Warnings-Count", result.warningCount())
                .header("X-Conversion-Errors-Count", result.diagnostics().stream()
                        .filter(d -> d.severity() == DiagnosticSeverity.ERROR).count())
                .header("X-Conversion-Diagnostic-Codes", diagnosticCodesHeader(result.diagnostics()))
                .build();
    }

    @POST
    @Path("/convert/detailed")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Validate and convert a document via JSON request, returning full diagnostics, verification status, and canonical preview")
    public ConversionResponseDto convertDetailed(ConversionRequestDto request) {
        if (request == null) {
            throw new ConversionException(400, "EMPTY_REQUEST", "Request body is required");
        }
        if (request.targetFormat() == null || request.targetFormat().isBlank()) {
            throw new ConversionException(400, "MISSING_TARGET_FORMAT", "'targetFormat' field is required");
        }
        byte[] raw;
        if (request.contentBase64() != null && !request.contentBase64().isBlank()) {
            // Reject before allocating the decoded array; exact check below.
            PayloadSizeLimit.checkBase64Length(request.contentBase64(), maxPayloadBytes);
            raw = Base64.getDecoder().decode(request.contentBase64());
        } else if (request.content() != null && !request.content().isBlank()) {
            PayloadSizeLimit.checkTextLength(request.content(), maxPayloadBytes);
            raw = request.content().getBytes(StandardCharsets.UTF_8);
        } else {
            throw new ConversionException(400, "EMPTY_PAYLOAD", "Provide either 'content' or 'contentBase64'");
        }
        PayloadSizeLimit.check(raw, maxPayloadBytes);

        FormatId targetId = FormatId.parse(request.targetFormat());
        FormatId sourceId = request.sourceFormat() != null && !request.sourceFormat().isBlank()
                ? FormatId.parse(request.sourceFormat()) : null;

        ConversionResult result = engine.convert(
                raw, targetId, sourceId, request.documentType(), request.fileName(), request.shouldFailOnValidationError());
        return toDetailedDto(result);
    }

    @POST
    @Path("/convert/upload")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Upload an invoice file via multipart/form-data, validate attributes, and convert with full diagnostics")
    public ConversionResponseDto convertUpload(
            @RestForm("file") FileUpload file,
            @RestForm("targetFormat") String targetFormat,
            @RestForm("sourceFormat") String sourceFormat,
            @RestForm("documentType") DocumentType documentType,
            @RestForm("failOnValidationError") Boolean failOnValidationError
    ) {
        if (file == null || file.uploadedFile() == null) {
            throw new ConversionException(400, "MISSING_FILE", "Form field 'file' is required");
        }
        if (targetFormat == null || targetFormat.isBlank()) {
            throw new ConversionException(400, "MISSING_TARGET_FORMAT", "Form field 'targetFormat' is required");
        }
        // Reject from the reported upload size before reading the temp file
        // into heap; the framework max-multipart-file-size limit already
        // bounded how much was written to disk.
        PayloadSizeLimit.check(file.size(), maxPayloadBytes);
        byte[] raw;
        try {
            raw = Files.readAllBytes(file.uploadedFile());
        } catch (IOException e) {
            // Generic message only: IOException messages embed the server
            // temp-file path. Cause kept for server-side logging.
            throw new ConversionException(500, "FILE_READ_ERROR", "Failed to read uploaded file",
                    List.of(), e);
        }
        PayloadSizeLimit.check(raw, maxPayloadBytes);
        FormatId targetId = FormatId.parse(targetFormat);
        FormatId sourceId = sourceFormat != null && !sourceFormat.isBlank() ? FormatId.parse(sourceFormat) : null;
        boolean failOnError = failOnValidationError == null || failOnValidationError;

        ConversionResult result = engine.convert(raw, targetId, sourceId, documentType, file.fileName(), failOnError);
        return toDetailedDto(result);
    }

    /**
     * Distinct diagnostic codes for the raw conversion endpoint, so callers
     * that receive only the converted document can still see which
     * validation/loss diagnostics fired (full diagnostics are available from
     * /convert/detailed). Bounded to keep the header size sane.
     */
    private static String diagnosticCodesHeader(List<io.einvoice.platform.conversion.entity.ConversionDiagnostic> diagnostics) {
        String codes = diagnostics.stream()
                .map(io.einvoice.platform.conversion.entity.ConversionDiagnostic::code)
                .distinct()
                .collect(java.util.stream.Collectors.joining(","));
        return codes.length() > 1024 ? codes.substring(0, 1024) : codes;
    }

    private ConversionResponseDto toDetailedDto(ConversionResult result) {
        return new ConversionResponseDto(
                result.sourceFormat().value(),
                result.targetFormat().value(),
                result.documentType(),
                result.detectionConfidence(),
                result.detectedSourceVersion(),
                result.outputMediaType(),
                result.suggestedFileName(),
                new String(result.outputContent(), StandardCharsets.UTF_8),
                Base64.getEncoder().encodeToString(result.outputContent()),
                result.verified(),
                result.warningCount(),
                result.diagnostics(),
                result.canonicalDocument()
        );
    }
}
