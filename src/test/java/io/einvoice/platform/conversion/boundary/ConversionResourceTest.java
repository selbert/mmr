package io.einvoice.platform.conversion.boundary;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

@QuarkusTest
class ConversionResourceTest {

    @Test
    void listsAllRegisteredFormats() {
        given()
                .when().get("/api/v1/documents/formats")
                .then()
                .statusCode(200)
                .body("size()", is(8))
                .body("id", hasItems(
                        "UBL_21", "ZUGFERD_CII", "YELLOWBILL_2", "YELLOWBILL_3",
                        "SAP_IDOC_INVOIC", "UNEDIFACT_INVOIC", "SWISS_QR_BILL", "UBL_ORDER"
                ));
    }

    @Test
    void detectsIncomingYellowbill3Automatically() throws IOException {
        byte[] yb3 = readSample("/samples/sample-yellowbill-3.xml");

        given()
                .contentType("application/xml")
                .body(yb3)
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(200)
                .body("detected", is(true))
                .body("format", equalTo("YELLOWBILL_3"))
                .body("documentType", equalTo("INVOICE"))
                .body("confidence", greaterThanOrEqualTo(0.95f));
    }

    @Test
    void parsesAndValidatesIncomingUblInvoice() throws IOException {
        byte[] ubl = readSample("/samples/sample-ubl-21.xml");

        given()
                .contentType("application/xml")
                .body(ubl)
                .when().post("/api/v1/documents/validate")
                .then()
                .statusCode(200)
                .body("valid", is(true))
                .body("sourceFormat", equalTo("UBL_21"))
                .body("errorCount", is(0))
                .body("canonicalDocument.documentNumber", equalTo("INV-2026-1001"))
                .body("canonicalDocument.totals.payableAmount", is(1081.00f));
    }

    @Test
    void convertsRawPayloadWithFormatAliases() throws IOException {
        byte[] edifact = readSample("/samples/sample-unedifact-invoic.edi");

        // Using alias "ubi" -> UBL_21 to prove alias friendliness
        given()
                .contentType("text/plain")
                .queryParam("targetFormat", "ubi")
                .body(edifact)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(200)
                .header("X-Source-Format", equalTo("UNEDIFACT_INVOIC"))
                .header("X-Target-Format", equalTo("UBL_21"))
                .header("X-Document-Type", equalTo("INVOICE"))
                .header("Content-Disposition", containsString("EDI-2026-6006-ubl_21.xml"))
                .body(containsString("urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"))
                .body(containsString("EDI-2026-6006"));
    }

    @Test
    void convertsViaDetailedJsonEndpointWithDiagnostics() throws IOException {
        String idocXml = new String(readSample("/samples/sample-sap-idoc.xml"), StandardCharsets.UTF_8);
        ConversionRequestDto req = new ConversionRequestDto(
                idocXml, null, "SWISS_QR_BILL", null, null, "invoice.xml"
        );

        given()
                .contentType(ContentType.JSON)
                .body(req)
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("SAP_IDOC_INVOIC"))
                .body("targetFormat", equalTo("SWISS_QR_BILL"))
                .body("outputText", containsString("SPC"))
                .body("outputText", containsString("540.50"))
                .body("outputBase64", notNullValue())
                .body("errorCount", is(0))
                .body("warningCount", greaterThanOrEqualTo(1));
    }

    @Test
    void convertsViaMultipartUploadEndpoint() throws IOException {
        byte[] yb2 = readSample("/samples/sample-yellowbill-2.xml");

        given()
                .multiPart("file", "yellowbill2.xml", yb2, "application/xml")
                .multiPart("targetFormat", "ZUGFERD_CII")
                .when().post("/api/v1/documents/convert/upload")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("YELLOWBILL_2"))
                .body("targetFormat", equalTo("ZUGFERD_CII"))
                .body("outputText", containsString("CrossIndustryInvoice"))
                .body("outputText", containsString("YB2-2026-3003"));
    }

    @Test
    void returns422WhenIncomingPayloadCannotBeRecognized() {
        given()
                .contentType("text/plain")
                .queryParam("targetFormat", "UBL_21")
                .body("not a known invoice format at all")
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(422)
                .body("errorCode", equalTo("UNRECOGNIZED_FORMAT"));
    }

    @Test
    void returns400WhenTargetFormatMissing() throws IOException {
        byte[] ubl = readSample("/samples/sample-ubl-21.xml");

        given()
                .contentType("application/xml")
                .body(ubl)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("MISSING_TARGET_FORMAT"));
    }

    private byte[] readSample(String resourcePath) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
            if (is == null) {
                throw new IllegalStateException("Missing resource: " + resourcePath);
            }
            return is.readAllBytes();
        }
    }
}
