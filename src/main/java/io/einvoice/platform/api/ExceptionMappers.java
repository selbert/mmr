package io.einvoice.platform.api;

import io.einvoice.platform.api.dto.ErrorResponseDto;
import io.einvoice.platform.engine.ConversionException;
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
