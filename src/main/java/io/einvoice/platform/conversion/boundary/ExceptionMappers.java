package io.einvoice.platform.conversion.boundary;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.ConversionException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.List;

/**
 * Maps domain, client, framework, and unexpected exceptions into structured
 * JSON error responses.
 *
 * <p>Client-facing messages are curated: domain errors below 500 keep their
 * message (written for API consumers), while 5xx domain errors, framework
 * errors, illegal arguments, and unexpected exceptions return a generic
 * message with a stable error code. Internal details (exception messages,
 * file paths, stack traces) are logged server-side only.
 */
public class ExceptionMappers {

    private static final Logger LOG = Logger.getLogger(ExceptionMappers.class);

    static final String GENERIC_MESSAGE = "An unexpected error occurred";

    @ServerExceptionMapper
    public Response mapConversionException(ConversionException ex) {
        if (ex.httpStatus() >= 500) {
            // Server-side failure: log the full exception (including cause)
            // for operators, but never echo its message to the client — it
            // may embed internal paths or implementation details. The stable
            // error code and curated diagnostics are still returned.
            LOG.errorf(ex, "Conversion failed with %s (HTTP %d)", ex.errorCode(), ex.httpStatus());
            return error(ex.httpStatus(), ex.errorCode(), GENERIC_MESSAGE, ex.diagnostics());
        }
        return error(ex.httpStatus(), ex.errorCode(), ex.getMessage(), ex.diagnostics());
    }

    @ServerExceptionMapper
    public Response mapIllegalArgumentException(IllegalArgumentException ex) {
        // IllegalArgumentException can originate anywhere (JDK parsers,
        // decoders, libraries), so its message is not curated for clients
        // and must not be echoed. Log it server-side for diagnosis.
        LOG.debugf(ex, "Invalid request rejected: %s", ex.getMessage());
        return error(400, "INVALID_REQUEST", "The request is invalid", List.of());
    }

    /**
     * Malformed JSON request bodies are client errors, not 500s. Parser
     * messages (positions, snippets of the submitted body) are not echoed.
     */
    @ServerExceptionMapper
    public Response mapJsonProcessingException(JsonProcessingException ex) {
        LOG.debugf(ex, "Malformed JSON request rejected: %s", ex.getMessage());
        return error(400, "INVALID_REQUEST", "The request is invalid", List.of());
    }

    /**
     * Framework errors (unknown path, wrong method, unsupported media type,
     * malformed request, ...) keep their HTTP status instead of being
     * flattened to 500 by the catch-all mapper below. The framework message
     * is not echoed; clients get a stable error code per status.
     */
    @ServerExceptionMapper
    public Response mapWebApplicationException(WebApplicationException ex) {
        int status = ex.getResponse() != null ? ex.getResponse().getStatus() : 500;
        if (status >= 500) {
            LOG.errorf(ex, "Framework error (HTTP %d)", status);
            return error(status, "INTERNAL_ERROR", GENERIC_MESSAGE, List.of());
        }
        LOG.debugf(ex, "Framework client error (HTTP %d)", status);
        return error(status, frameworkErrorCode(status), frameworkMessage(status), List.of());
    }

    /**
     * Catch-all for unexpected exceptions. RESTEasy Reactive selects the most
     * specific mapper first, so ConversionException, IllegalArgumentException,
     * and WebApplicationException still reach their own mappers above; only
     * truly unexpected failures land here. The exception message and stack
     * trace are logged server-side only — the client gets a generic message,
     * never internal details (paths, SQL, credentials, or implementation
     * internals that could leak via a message).
     */
    @ServerExceptionMapper
    public Response mapUnexpectedException(Exception ex) {
        if (ex instanceof WebApplicationException web) {
            return mapWebApplicationException(web);
        }
        LOG.error("Unexpected error while handling request", ex);
        return error(500, "INTERNAL_ERROR", GENERIC_MESSAGE, List.of());
    }

    private static String frameworkErrorCode(int status) {
        return switch (status) {
            case 400 -> "INVALID_REQUEST";
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 409 -> "CONFLICT";
            case 413 -> "PAYLOAD_TOO_LARGE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            case 422 -> "UNPROCESSABLE_ENTITY";
            case 429 -> "TOO_MANY_REQUESTS";
            default -> "CLIENT_ERROR";
        };
    }

    private static String frameworkMessage(int status) {
        return switch (status) {
            case 400 -> "The request is invalid";
            case 401 -> "Authentication is required";
            case 403 -> "Access is forbidden";
            case 404 -> "The requested resource was not found";
            case 405 -> "The HTTP method is not allowed for this resource";
            case 406 -> "The requested media type is not acceptable";
            case 409 -> "The request conflicts with the current state";
            case 413 -> "Request body exceeds the maximum allowed size";
            case 415 -> "The request media type is not supported";
            case 422 -> "The request could not be processed";
            case 429 -> "Too many requests";
            default -> "The request could not be processed";
        };
    }

    private static Response error(int status, String errorCode, String message,
                                  List<ConversionDiagnostic> diagnostics) {
        ErrorResponseDto body = new ErrorResponseDto(status, errorCode, message, diagnostics);
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .entity(body)
                .build();
    }
}
