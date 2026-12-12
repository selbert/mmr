package io.einvoice.platform.conversion.boundary;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * End-to-end HTTP tests for the first Order format (UBL 2.1 Order):
 * format listing, auto-detection, Order -> Order conversion, and rejection
 * of Order -> Invoice conversion (different document types cannot convert).
 */
@QuarkusTest
class OrderE2ETest {

    @Test
    void listsUblOrderAsTheOnlyOrderFormat() {
        given()
                .queryParam("documentType", "ORDER")
                .when().get("/api/v1/documents/formats")
                .then()
                .statusCode(200)
                .body("size()", is(1))
                .body("id", hasItem("UBL_ORDER"));

        // Invoice formats are unaffected: still 7.
        given()
                .queryParam("documentType", "INVOICE")
                .when().get("/api/v1/documents/formats")
                .then()
                .statusCode(200)
                .body("size()", is(7));
    }

    @Test
    void detectsSampleOrderAsUblOrder() throws IOException {
        byte[] order = readSample("/samples/sample-ubl-order.xml");

        given()
                .contentType("application/xml")
                .body(order)
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(200)
                .body("detected", is(true))
                .body("format", equalTo("UBL_ORDER"))
                .body("documentType", equalTo("ORDER"));
    }

    @Test
    void convertsOrderToUblOrderAndReparsesIt() throws IOException {
        byte[] order = readSample("/samples/sample-ubl-order.xml");

        byte[] converted = given()
                .contentType("application/xml")
                .queryParam("targetFormat", "UBL_ORDER")
                .body(order)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(200)
                .header("X-Source-Format", equalTo("UBL_ORDER"))
                .header("X-Target-Format", equalTo("UBL_ORDER"))
                .header("X-Document-Type", equalTo("ORDER"))
                .extract().asByteArray();

        given()
                .contentType("application/xml")
                .body(converted)
                .when().post("/api/v1/documents/parse")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("UBL_ORDER"))
                .body("documentType", equalTo("ORDER"))
                .body("valid", is(true))
                .body("canonicalDocument.documentNumber", equalTo("PO-2026-5501"))
                .body("canonicalDocument.currencyCode", equalTo("CHF"))
                .body("canonicalDocument.buyer.name", equalTo("Muster GmbH"))
                .body("canonicalDocument.seller.name", equalTo("Alpine Cloud AG"));
    }

    @Test
    void rejectsOrderToInvoiceConversion() throws IOException {
        byte[] order = readSample("/samples/sample-ubl-order.xml");

        given()
                .contentType("application/xml")
                .queryParam("targetFormat", "UBL_21")
                .body(order)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(400)
                .body("errorCode", equalTo("TARGET_UNSUPPORTED_DOCUMENT_TYPE"));
    }

    private byte[] readSample(String path) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(path)) {
            assertNotNull(is, "Missing sample fixture: " + path);
            return is.readAllBytes();
        }
    }
}
