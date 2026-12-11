package io.einvoice.platform.e2e;

import io.einvoice.platform.api.dto.ConversionRequestDto;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end HTTP tests for real-world business scenarios:
 * Credit Notes (381), multi-VAT invoices, EDIFACT reserved-character escaping,
 * Swiss QR-bill combined addresses (K), SCOR auto-normalization, and non-CHF/EUR currency warnings.
 */
@QuarkusTest
class BusinessScenariosE2ETest {

    @Test
    void convertsUblCreditNoteAcrossAllFormatsAndWarnsOnSwissQrBill() throws IOException {
        byte[] creditNote = readSample("/samples/sample-ubl-credit-note.xml");

        List<String> richFormats = List.of(
                "UBL_21", "ZUGFERD_CII", "YELLOWBILL_2", "YELLOWBILL_3", "SAP_IDOC_INVOIC", "UNEDIFACT_INVOIC"
        );
        for (String target : richFormats) {
            byte[] converted = given()
                    .contentType("application/xml")
                    .queryParam("targetFormat", target)
                    .body(creditNote)
                    .when().post("/api/v1/documents/convert")
                    .then()
                    .statusCode(200)
                    .header("X-Source-Format", equalTo("UBL_21"))
                    .header("X-Target-Format", equalTo(target))
                    .extract().asByteArray();

            given()
                    .contentType("application/octet-stream")
                    .body(converted)
                    .when().post("/api/v1/documents/parse")
                    .then()
                    .statusCode(200)
                    .body("sourceFormat", equalTo(target))
                    .body("canonicalDocument.documentNumber", equalTo("CN-2026-9001"))
                    .body("canonicalDocument.typeCode", equalTo("CREDIT_NOTE"))
                    .body("canonicalDocument.totals.payableAmount", is(216.20f));
        }

        // Converting a Credit Note to Swiss QR-bill must emit LOSS_CREDIT_NOTE_TYPE warning
        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(
                        new String(creditNote, StandardCharsets.UTF_8), null, "SWISS_QR_BILL", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("diagnostics.code", hasItem("LOSS_CREDIT_NOTE_TYPE"))
                .body("diagnostics.code", hasItem("SWISS_QR_MISSING_IBAN"));
    }

    @Test
    void preservesMultipleVatRatesAcrossRichFormatsAndWarnsOnSwissQrBill() throws IOException {
        byte[] multiVatUbl = readSample("/samples/sample-ubl-multivat-special-chars.xml");

        for (String target : List.of("ZUGFERD_CII", "YELLOWBILL_2", "YELLOWBILL_3", "SAP_IDOC_INVOIC", "UNEDIFACT_INVOIC")) {
            byte[] converted = given()
                    .contentType("application/xml")
                    .queryParam("targetFormat", target)
                    .body(multiVatUbl)
                    .when().post("/api/v1/documents/convert")
                    .then()
                    .statusCode(200)
                    .extract().asByteArray();

            JsonPath parsed = given()
                    .contentType("application/octet-stream")
                    .body(converted)
                    .when().post("/api/v1/documents/parse")
                    .then()
                    .statusCode(200)
                    .body("valid", is(true))
                    .extract().jsonPath();

            assertEquals(2, parsed.getList("canonicalDocument.taxSubtotals").size(),
                    "Expected 2 VAT subtotals after converting to " + target);
            assertEquals(2, parsed.getList("canonicalDocument.lineItems").size(),
                    "Expected 2 line items after converting to " + target);
            assertEquals(0, new BigDecimal("745.70").compareTo(
                    new BigDecimal(parsed.getString("canonicalDocument.totals.payableAmount"))));
        }

        // Converting multi-VAT invoice with non-QR IBAN + non-SCOR reference to Swiss QR-bill
        // should emit LOSS_MULTIPLE_TAX_RATES and normalize the reference into valid ISO 11649 SCOR!
        JsonPath qrResp = given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(
                        new String(multiVatUbl, StandardCharsets.UTF_8), null, "SWISS_QR_BILL", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("diagnostics.code", hasItem("LOSS_MULTIPLE_TAX_RATES"))
                .body("diagnostics.code", hasItem("SWISS_QR_NORMALIZED_SCOR"))
                .body("outputText", containsString("SCOR\r\nRF"))
                .extract().jsonPath();

        // Re-validate the generated Swiss QR-bill to ensure normalized SCOR passes checksum validation with 0 warnings!
        String qrText = qrResp.getString("outputText");
        given()
                .contentType("text/plain")
                .body(qrText)
                .when().post("/api/v1/documents/validate")
                .then()
                .statusCode(200)
                .body("valid", is(true))
                .body("warningCount", is(0));
    }

    @Test
    void roundTripsEdifactReservedCharactersWithoutCorruption() throws IOException {
        byte[] specialCharUbl = readSample("/samples/sample-ubl-multivat-special-chars.xml");

        // UBL -> UN/EDIFACT (contains +, :, ' in seller name and line item names!)
        byte[] edifactBytes = given()
                .contentType("application/xml")
                .queryParam("targetFormat", "UNEDIFACT_INVOIC")
                .body(specialCharUbl)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(200)
                .extract().asByteArray();

        String ediText = new String(edifactBytes, StandardCharsets.UTF_8);
        assertTrue(ediText.contains("Swiss Gastro ?+ Supply?: AG"),
                "Expected EDIFACT release character escaping in NAD segment, got:\n" + ediText);
        assertTrue(ediText.contains("Arabica Roast ?'Premium?'"),
                "Expected EDIFACT apostrophe escaping in IMD segment, got:\n" + ediText);

        // UN/EDIFACT -> UBL 2.1 -> parse and verify exact unescaped strings survived!
        byte[] roundTrippedUbl = given()
                .contentType("text/plain")
                .queryParam("targetFormat", "UBL_21")
                .body(edifactBytes)
                .when().post("/api/v1/documents/convert")
                .then()
                .statusCode(200)
                .extract().asByteArray();

        given()
                .contentType("application/xml")
                .body(roundTrippedUbl)
                .when().post("/api/v1/documents/parse")
                .then()
                .statusCode(200)
                .body("canonicalDocument.seller.name", equalTo("Swiss Gastro + Supply: AG"))
                .body("canonicalDocument.lineItems[0].name", equalTo("Espresso Machine Service: Full + Parts"))
                .body("canonicalDocument.lineItems[1].name", equalTo("Arabica Roast 'Premium'"));
    }

    @Test
    void parsesCombinedAddressSwissQrBillWithoutSwicoS1AndConvertsToYellowbill3() throws IOException {
        byte[] combinedQr = readSample("/samples/sample-swiss-qr-combined.txt");

        JsonPath resp = given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(
                        new String(combinedQr, StandardCharsets.UTF_8), null, "YELLOWBILL_3", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("SWISS_QR_BILL"))
                .body("targetFormat", equalTo("YELLOWBILL_3"))
                .body("diagnostics.code", hasItem("SWISS_QR_NO_SWICO_S1"))
                .body("diagnostics.code", hasItem("SYNTHESIZED_SUMMARY_LINE"))
                .body("canonicalDocument.seller.name", equalTo("Alpine Consulting GmbH"))
                .body("canonicalDocument.seller.address.postalCode", equalTo("8001"))
                .body("canonicalDocument.seller.address.city", equalTo("Zurich"))
                .body("canonicalDocument.buyer.name", equalTo("Max Mustermann"))
                .body("canonicalDocument.buyer.address.postalCode", equalTo("3000"))
                .body("canonicalDocument.buyer.address.city", equalTo("Bern"))
                .body("canonicalDocument.paymentMeans.referenceType", equalTo("SCOR"))
                .body("canonicalDocument.paymentMeans.paymentReference", equalTo("RF18539007547034"))
                .body("canonicalDocument.totals.payableAmount", is(450.00f))
                .extract().jsonPath();

        // Confirm produced Yellowbill 3 is valid XML re-detected as YELLOWBILL_3
        given()
                .contentType("application/xml")
                .body(resp.getString("outputText"))
                .when().post("/api/v1/documents/detect")
                .then()
                .statusCode(200)
                .body("format", equalTo("YELLOWBILL_3"));
    }

    @Test
    void warnsWhenConvertingNonChfEurCurrencyToSwissQrBill() throws IOException {
        String usdUbl = new String(readSample("/samples/sample-ubl-21.xml"), StandardCharsets.UTF_8)
                .replace(">CHF<", ">USD<")
                .replace("currencyID=\"CHF\"", "currencyID=\"USD\"");

        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(usdUbl, null, "SWISS_QR_BILL", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("diagnostics.code", hasItem("SWISS_QR_UNSUPPORTED_CURRENCY"))
                .body("outputText", containsString("\r\nUSD\r\n"));
    }

    private byte[] readSample(String path) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(path)) {
            assertNotNull(is, "Missing sample fixture: " + path);
            return is.readAllBytes();
        }
    }
}
