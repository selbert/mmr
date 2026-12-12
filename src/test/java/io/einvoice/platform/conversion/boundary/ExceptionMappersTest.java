package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plain-JUnit tests for ExceptionMappers: the generic mapper must never leak
 * internal details, while the specific mappers keep their own behaviour.
 * No Quarkus needed.
 */
class ExceptionMappersTest {

    private final ExceptionMappers mappers = new ExceptionMappers();

    @Test
    void genericMapperReturns500WithGenericMessageAndNoLeak() {
        Response response = mappers.mapUnexpectedException(
                new RuntimeException("DB password is hunter2; failed at /var/app/config.yml"));

        assertEquals(500, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals(500, body.status());
        assertEquals("INTERNAL_ERROR", body.errorCode());
        assertEquals("An unexpected error occurred", body.message());
        assertTrue(body.diagnostics().isEmpty());
        assertFalse(body.message().contains("hunter2"));
        assertFalse(body.message().contains("/var/app"));
    }

    @Test
    void genericMapperHandlesCheckedExceptionsToo() {
        Response response = mappers.mapUnexpectedException(
                new java.io.IOException("Connection to internal-db:5432 refused"));
        assertEquals(500, response.getStatus());
        assertEquals("INTERNAL_ERROR", ((ErrorResponseDto) response.getEntity()).errorCode());
        assertEquals("An unexpected error occurred", ((ErrorResponseDto) response.getEntity()).message());
    }

    @Test
    void conversionExceptionMapperStillWinsForDomainErrors() {
        Response response = mappers.mapConversionException(
                new ConversionException(422, "VALIDATION_FAILED", "Document failed validation"));
        assertEquals(422, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals("VALIDATION_FAILED", body.errorCode());
        assertEquals("Document failed validation", body.message());
    }

    @Test
    void illegalArgumentMapperStillReturns400() {
        Response response = mappers.mapIllegalArgumentException(
                new IllegalArgumentException("Format identifier must not be blank"));
        assertEquals(400, response.getStatus());
        assertEquals("INVALID_REQUEST", ((ErrorResponseDto) response.getEntity()).errorCode());
    }

    @Test
    void framework413MapsToPayloadTooLargeWithoutLeakingMessage() {
        Response response = mappers.mapWebApplicationException(
                new ClientErrorException("Request entity too large: internal detail", 413));
        assertEquals(413, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals(413, body.status());
        assertEquals("PAYLOAD_TOO_LARGE", body.errorCode());
        assertFalse(body.message().contains("internal detail"));
    }

    @Test
    void otherFrameworkStatusesArePreservedWithoutLeakingMessage() {
        Response response = mappers.mapWebApplicationException(
                new WebApplicationException("secret path /tmp/upload123", 415));
        assertEquals(415, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals("HTTP_415", body.errorCode());
        assertFalse(body.message().contains("secret"));
    }
}
