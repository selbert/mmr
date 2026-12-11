package io.einvoice.platform.api;

import io.einvoice.platform.api.dto.ErrorResponseDto;
import io.einvoice.platform.engine.ConversionException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.List;

/**
 * Maps domain and validation exceptions into structured JSON error responses.
 */
public class ExceptionMappers {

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
}
