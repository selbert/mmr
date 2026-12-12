package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.List;

/**
 * Maps domain and validation exceptions into structured JSON error responses.
 */
public class ExceptionMappers {

    private static final Logger LOG = Logger.getLogger(ExceptionMappers.class);

    @ServerExceptionMapper
    public Response mapConversionException(ConversionException ex) {
        ErrorResponseDto body = new ErrorResponseDto(
                ex.httpStatus(),
                ex.errorCode(),
                ex.getMessage(),
                ex.diagnostics()
        );
        return Response.status(ex.httpStatus())
                .type(MediaType.APPLICATION_JSON)
                .entity(body)
                .build();
    }

    @ServerExceptionMapper
    public Response mapIllegalArgumentException(IllegalArgumentException ex) {
        ErrorResponseDto body = new ErrorResponseDto(
                400,
                "INVALID_REQUEST",
                ex.getMessage(),
                List.of()
        );
        return Response.status(400)
                .type(MediaType.APPLICATION_JSON)
                .entity(body)
                .build();
    }

    /**
     * Framework-raised HTTP errors (e.g. RESTEasy/Vert.x rejecting an
     * oversized request body before the resource runs). A 413 is reported
     * with the same {@code PAYLOAD_TOO_LARGE} error code as the application
     * payload limit, so clients see one consistent shape whichever line of
     * defence rejected the body. Other statuses are preserved with a generic
     * message: the framework exception message is never echoed, as it can
     * contain internal details.
     */
    @ServerExceptionMapper
    public Response mapWebApplicationException(WebApplicationException ex) {
        int status = ex.getResponse() != null ? ex.getResponse().getStatus() : 500;
        String errorCode = status == 413 ? "PAYLOAD_TOO_LARGE" : "HTTP_" + status;
        String message = status == 413
                ? "Request body exceeds the maximum allowed size"
                : "Request could not be processed";
        ErrorResponseDto body = new ErrorResponseDto(status, errorCode, message, List.of());
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .entity(body)
                .build();
    }

    /**
     * Catch-all for unexpected exceptions. RESTEasy Reactive selects the most
     * specific mapper first, so ConversionException and IllegalArgumentException
     * still reach their own mappers above; only truly unexpected failures land
     * here. The exception message and stack trace are logged server-side only —
     * the client gets a generic message, never internal details (paths, SQL,
     * credentials, or implementation internals that could leak via a message).
     */
    @ServerExceptionMapper
    public Response mapUnexpectedException(Exception ex) {
        LOG.error("Unexpected error while handling request", ex);
        ErrorResponseDto body = new ErrorResponseDto(
                500,
                "INTERNAL_ERROR",
                "An unexpected error occurred",
                List.of()
        );
        return Response.status(500)
                .type(MediaType.APPLICATION_JSON)
                .entity(body)
                .build();
    }
}
