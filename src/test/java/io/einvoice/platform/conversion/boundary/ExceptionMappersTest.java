package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plain-JUnit tests for ExceptionMappers: no mapper may leak internal
 * details, domain errors below 500 keep their curated message, and
 * framework errors keep their HTTP status. No Quarkus needed.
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
    void serverSideConversionExceptionKeepsCodeButNotMessage() {
        Response response = mappers.mapConversionException(
                new ConversionException(500, "FILE_READ_ERROR",
                        "Failed to read uploaded file: /tmp/quarkus-upload-1234.tmp (No such file)",
                        List.of(), new java.io.IOException("secret path /tmp/quarkus-upload-1234.tmp")));
        assertEquals(500, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals("FILE_READ_ERROR", body.errorCode());
        assertEquals("An unexpected error occurred", body.message());
        assertFalse(body.message().contains("/tmp"));
    }

    @Test
    void illegalArgumentMapperReturns400WithoutEchoingMessage() {
        Response response = mappers.mapIllegalArgumentException(
                new IllegalArgumentException("Illegal base64 character 25 at /internal/decoder"));
        assertEquals(400, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals("INVALID_REQUEST", body.errorCode());
        assertEquals("The request is invalid", body.message());
        assertFalse(body.message().contains("base64"));
        assertFalse(body.message().contains("/internal"));
    }

    @Test
    void frameworkErrorsKeepTheirStatusAndStableCode() {
        assertFrameworkError(mappers.mapWebApplicationException(new NotFoundException("no route /secret")),
                404, "NOT_FOUND");
        assertFrameworkError(mappers.mapWebApplicationException(new NotAllowedException("GET")),
                405, "METHOD_NOT_ALLOWED");
        assertFrameworkError(mappers.mapWebApplicationException(new NotSupportedException("text/plain")),
                415, "UNSUPPORTED_MEDIA_TYPE");
        assertFrameworkError(mappers.mapWebApplicationException(new WebApplicationException(400)),
                400, "INVALID_REQUEST");
    }

    @Test
    void catchAllDoesNotFlattenFrameworkErrorsTo500() {
        Response response = mappers.mapUnexpectedException(new NotFoundException());
        assertEquals(404, response.getStatus());
        assertEquals("NOT_FOUND", ((ErrorResponseDto) response.getEntity()).errorCode());
    }

    @Test
    void frameworkServerErrorIsGeneric() {
        Response response = mappers.mapWebApplicationException(
                new WebApplicationException("upstream internal-db:5432 down", 503));
        assertEquals(503, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals("INTERNAL_ERROR", body.errorCode());
        assertEquals("An unexpected error occurred", body.message());
        assertFalse(body.message().contains("internal-db"));
    }

    @Test
    void malformedJsonIs400WithoutParserDetails() {
        Response response = mappers.mapJsonProcessingException(
                new com.fasterxml.jackson.core.JsonParseException(null, "Unexpected character at /secret/input"));
        assertEquals(400, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals("INVALID_REQUEST", body.errorCode());
        assertFalse(body.message().contains("/secret"));
    }

    private static void assertFrameworkError(Response response, int status, String errorCode) {
        assertEquals(status, response.getStatus());
        ErrorResponseDto body = (ErrorResponseDto) response.getEntity();
        assertEquals(status, body.status());
        assertEquals(errorCode, body.errorCode());
        assertFalse(body.message().isBlank());
        assertFalse(body.message().contains("/secret"));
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
        assertEquals("UNSUPPORTED_MEDIA_TYPE", body.errorCode());
        assertFalse(body.message().contains("secret"));
    }
}
