package io.einvoice.platform.conversion.boundary;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * End-to-end HTTP tests for semantic validation diagnostics, XXE XML security hardening,
 * negative/error HTTP responses, format filtering, OpenAPI, Swagger UI, and Quarkus Health endpoints.
 */
@QuarkusTest
@TestProfile(ValidationSecurityAndOpsE2ETest.SmallPayloadLimitProfile.class)
class ValidationSecurityAndOpsE2ETest {

    /**
     * Lowers the payload limit for this test class to 8 KiB so the oversized-payload
     * tests do not need a 10 MiB body. All sample fixtures used by the other tests
     * in this class are below 6 KiB, so they are unaffected.
     */
    public static class SmallPayloadLimitProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("app.max-payload-bytes", "8192");
        }
    }

    @Test
    void reportsAllSemanticAndChecksumValidationDiagnostics() throws IOException {
        byte[] invalidUbl = readSample("/samples/sample-invalid-ubl.xml");

        given()
                .contentType("application/xml")
                .body(invalidUbl)
                .when().post("/api/v1/documents/validate")
                .then()
                .statusCode(200)
                .body("valid", is(false))
                // Strict validation: arithmetic mismatches and invalid
                // IBAN/QRR checksums are ERRORs now, not warnings.
                .body("errorCount", greaterThanOrEqualTo(5))
                .body("diagnostics.code", hasItems(
                        "INVALID_CURRENCY",
                        "LINE_TOTAL_MISMATCH",
                        "GROSS_TOTAL_MISMATCH",
                        "TAX_SUBTOTAL_MISMATCH",
                        "INVALID_IBAN_CHECKSUM",
                        "INVALID_QRR_CHECKSUM"
                ));
    }

    @Test
    void blocksConversionWhenInvoiceAttributesFailValidationAndSupportsBestEffortOverride() throws IOException {
        byte[] invalidUbl = readSample("/samples/sample-invalid-ubl.xml");

        // Default strict mode (failOnValidationError=true): rejects conversion with HTTP 422 VALIDATION_FAILED
        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "YELLOWBILL_3")
                .body(invalidUbl)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("diagnostics.code", hasItems("INVALID_CURRENCY", "INVALID_IBAN_CHECKSUM", "INVALID_QRR_CHECKSUM"));

        // Detailed JSON endpoint with failOnValidationError=false allows best-effort conversion while surfacing diagnostics.
        // verified=false is correct here, not a regression: the fixture declares a tax total of
        // 50.00 while its only tax subtotal is 10.00, and serialization writes the breakdown sum
        // (BR-CO-14), so post-conversion verification rightly reports the tax-total mismatch
        // (POST_CONVERSION_ATTRIBUTE_MISMATCH) instead of claiming the broken attributes were
        // preserved; a lossy conversion must not claim full verification.
        String invalidXml = new String(invalidUbl, java.nio.charset.StandardCharsets.UTF_8);
        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(invalidXml, null, "YELLOWBILL_3", null, null, null, false))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("UBL_21"))
                .body("targetFormat", equalTo("YELLOWBILL_3"))
                .body("verified", is(false))
                // Detailed DTO counts ERRORs explicitly, and best-effort output
                // built on ERROR diagnostics is never reported as verified.
                .body("errorCount", greaterThanOrEqualTo(5))
                .body("diagnostics.code", hasItems("INVALID_CURRENCY", "LINE_TOTAL_MISMATCH",
                        "POST_CONVERSION_ATTRIBUTE_MISMATCH", "POST_CONVERSION_ERROR_DIAGNOSTICS"));

        // Raw endpoint with explicit best-effort opt-in converts and surfaces
        // the diagnostic codes in response headers
        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "YELLOWBILL_3")
                .queryParam("failOnValidationError", "false")
                .body(invalidUbl)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(200)
                .header("X-Conversion-Verified", equalTo("false"))
                .header("X-Conversion-Diagnostic-Codes", containsString("INVALID_IBAN_CHECKSUM"))
                .header("X-Conversion-Diagnostic-Codes", containsString("POST_CONVERSION_ERROR_DIAGNOSTICS"));

        // Invoice with dueDate < issueDate, invalid ISO country code XX, and duplicate line IDs -> 422 VALIDATION_FAILED
        String badAttributesUbl = new String(readSample("/samples/sample-ubl-21.xml"), java.nio.charset.StandardCharsets.UTF_8)
                .replace("<cbc:DueDate>2026-12-15</cbc:DueDate>", "<cbc:DueDate>2026-10-01</cbc:DueDate>")
                .replaceFirst("<cbc:IdentificationCode>CH</cbc:IdentificationCode>", "<cbc:IdentificationCode>XX</cbc:IdentificationCode>")
                .replace("<cbc:ID>2</cbc:ID>", "<cbc:ID>1</cbc:ID>");

        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "ZUGFERD_CII")
                .body(badAttributesUbl)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("VALIDATION_FAILED"))
                .body("diagnostics.code", hasItems(
                        "DUE_DATE_BEFORE_ISSUE_DATE",
                        "INVALID_COUNTRY_CODE",
                        "DUPLICATE_LINE_ID"
                ));
    }

    @Test
    void blocksXxeDtdInjectionSafelyAcrossDetectParseAndConvertEndpoints() {
        String xxePayload = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [
                  <!ENTITY xxe SYSTEM "file:///etc/hosts">
                ]>
                <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                         xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
                  <cbc:ID>&xxe;</cbc:ID>
                </Invoice>
                """;

        // /detect must surface the DOCTYPE rejection, not report a plain
        // "not detected", and never expand the entity
        given()
                .contentType("application/xml")
                .body(xxePayload)
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("XML_DOCTYPE_NOT_ALLOWED"))
                .body(not(containsString("localhost")));

        // /parse with explicit sourceFormat must reject DTD with the same code
        given()
                .contentType("application/xml")
                .queryParam("sourceFormat", "UBL_21")
                .body(xxePayload)
                .when().post("/api/v1/documents/parse")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("XML_DOCTYPE_NOT_ALLOWED"))
                .body(not(containsString("127.0.0.1")));

        // /convert on the auto-detect path must surface the DOCTYPE
        // rejection instead of masking it as UNRECOGNIZED_FORMAT
        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "ZUGFERD_CII")
                .body(xxePayload)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("XML_DOCTYPE_NOT_ALLOWED"));
    }

    @Test
    void surfacesXmlLimitExceededOnAutoDetectPath() {
        // Depth 150 exceeds app.xml.max-depth=100; without an explicit
        // sourceFormat this used to be masked as UNRECOGNIZED_FORMAT.
        String deepXml = "<a>".repeat(150) + "x" + "</a>".repeat(150);

        given()
                .contentType("application/xml")
                .body(deepXml)
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("XML_LIMIT_EXCEEDED"));

        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "ZUGFERD_CII")
                .body(deepXml)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("XML_LIMIT_EXCEEDED"));
    }

    @Test
    void returnsStructuredErrorsForInvalidRequestsAndEdgeCases() throws IOException {
        byte[] validUbl = readSample("/samples/sample-ubl-21.xml");

        // Empty payload -> 400 EMPTY_PAYLOAD
        given()
                .contentType("application/octet-stream")
                .body(new byte[0])
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("EMPTY_PAYLOAD"));

        // Unsupported target format -> 400 UNSUPPORTED_FORMAT
        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "NON_EXISTENT_FORMAT")
                .body(validUbl)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("UNSUPPORTED_FORMAT"));

        // Unsupported documentType=ORDER on an invoice-only codec -> 400 UNSUPPORTED_DOCUMENT_TYPE
        given()
                .contentType("application/xml")
                .queryParam("sourceFormat", "UBL_21")
                .queryParam("documentType", "ORDER")
                .body(validUbl)
                .when().post("/api/v1/documents/parse")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("UNSUPPORTED_DOCUMENT_TYPE"));

        // Malformed XML with explicit sourceFormat -> 422 PARSE_ERROR
        given()
                .contentType("application/xml")
                .queryParam("sourceFormat", "UBL_21")
                .queryParam("targetFormat", "YELLOWBILL_3")
                .body("<Invoice><unclosed>")
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("PARSE_ERROR"));

        // Detailed JSON endpoint with invalid Base64 -> 400 INVALID_REQUEST
        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(null, "%%%NOT-BASE64%%%", "UBL_21", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_REQUEST"));

        // Detailed JSON endpoint with neither content nor contentBase64 -> 400 EMPTY_PAYLOAD
        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(null, null, "UBL_21", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("EMPTY_PAYLOAD"));
    }

    @Test
    void rejectsOversizedPayloadsWith413BeforeDetectionOrConversion() {
        // 9001 bytes: just over this class's 8 KiB test-profile limit.
        // The size check runs before format detection, so the content is irrelevant.
        byte[] oversized = new byte[9001];
        Arrays.fill(oversized, (byte) 'x');

        // Raw convert endpoint
        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "YELLOWBILL_3")
                .body(oversized)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("PAYLOAD_TOO_LARGE"));

        // Detect endpoint
        given()
                .contentType("application/xml")
                .body(oversized)
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("PAYLOAD_TOO_LARGE"));

        // Detailed JSON endpoint: the limit applies to the decoded bytes
        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(null, Base64.getEncoder().encodeToString(oversized),
                        "YELLOWBILL_3", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("PAYLOAD_TOO_LARGE"));

        // Parse and validate endpoints enforce the same limit
        given()
                .contentType("application/xml")
                .body(oversized)
                .when().post("/api/v1/documents/parse")
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("PAYLOAD_TOO_LARGE"));
        given()
                .contentType("application/xml")
                .body(oversized)
                .when().post("/api/v1/documents/validate")
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("PAYLOAD_TOO_LARGE"));

        // Multipart upload: rejected from the reported file size
        given()
                .multiPart("file", "oversized.xml", oversized, "application/xml")
                .multiPart("targetFormat", "YELLOWBILL_3")
                .when().post("/api/v1/documents/convert/upload")
                .then()
                .statusCode(413)
                .body("errorCode", equalTo("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void filtersFormatsByDocumentTypeAndExposesOpenApiSwaggerAndHealthEndpoints() {
        given()
                .queryParam("documentType", "INVOICE")
                .when().get("/api/v1/documents/formats")
                .then()
                .statusCode(200)
                .body("size()", is(7));

        given()
                .queryParam("documentType", "ORDER")
                .when().get("/api/v1/documents/formats")
                .then()
                .statusCode(200)
                .body("size()", is(1))
                .body("id", hasItem("UBL_ORDER"));

        // OpenAPI spec documents all endpoints
        given()
                .when().get("/q/openapi")
                .then()
                .statusCode(200)
                .body(containsString("/api/v1/documents/formats"))
                .body(containsString("/api/v1/documents/detect"))
                .body(containsString("/api/v1/documents/convert"))
                .body(containsString("/api/v1/documents/convert/detailed"))
                .body(containsString("/api/v1/documents/convert/upload"));

        // Swagger UI is reachable
        given()
                .when().get("/q/swagger-ui/")
                .then()
                .statusCode(200)
                .body(containsString("swagger-ui"))
                .body(containsString("OpenAPI UI"));

        // Health checks report UP
        given()
                .when().get("/q/health")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"));
        given()
                .when().get("/q/health/live")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"));
        given()
                .when().get("/q/health/ready")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"));
    }

    @Test
    void frameworkErrorsKeepTheirStatusInsteadOfBecoming500() {
        // Unknown path -> 404 NOT_FOUND, structured error body
        given()
                .when().get("/api/v1/documents/no-such-resource")
                .then()
                .statusCode(404)
                .body("errorCode", equalTo("NOT_FOUND"));

        // Wrong method on an existing resource -> 405 METHOD_NOT_ALLOWED
        given()
                .when().get("/api/v1/documents/convert")
                .then()
                .statusCode(405)
                .body("errorCode", equalTo("METHOD_NOT_ALLOWED"));

        // Unsupported media type on the JSON endpoint -> 415
        given()
                .contentType(ContentType.TEXT)
                .body("not json")
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(415)
                .body("errorCode", equalTo("UNSUPPORTED_MEDIA_TYPE"));

        // Malformed JSON -> 400, never 500, no parser internals in message
        given()
                .contentType(ContentType.JSON)
                .body("{not-json")
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("INVALID_REQUEST"));
    }

    private byte[] readSample(String path) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(path)) {
            assertNotNull(is, "Missing sample fixture: " + path);
            return is.readAllBytes();
        }
    }
}
