package io.einvoice.platform.conversion.boundary;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end HTTP tests exercising the entire conversion matrix (7x7 = 49 conversions),
 * multi-hop conversion chains, format aliases, Base64 JSON API, and multipart uploads.
 */
@QuarkusTest
class FullMatrixE2ETest {

    private static final Map<String, String> FORMAT_SAMPLES = new LinkedHashMap<>() {{
        put("UBL_21", "/samples/sample-ubl-21.xml");
        put("ZUGFERD_CII", "/samples/sample-zugferd-cii.xml");
        put("YELLOWBILL_2", "/samples/sample-yellowbill-2.xml");
        put("YELLOWBILL_3", "/samples/sample-yellowbill-3.xml");
        put("SAP_IDOC_INVOIC", "/samples/sample-sap-idoc.xml");
        put("UNEDIFACT_INVOIC", "/samples/sample-unedifact-invoic.edi");
        put("SWISS_QR_BILL", "/samples/sample-swiss-qr-bill.txt");
    }};

    @Test
    void executesFull7x7HttpConversionMatrixWithAutoDetectionAndSemanticVerification() throws IOException {
        for (Map.Entry<String, String> srcEntry : FORMAT_SAMPLES.entrySet()) {
            String sourceFormat = srcEntry.getKey();
            byte[] sourceBytes = readSample(srcEntry.getValue());

            // 1. Auto-detect source over HTTP without any filename hint
            given()
                    .contentType("application/octet-stream")
                    .body(sourceBytes)
                    .when().post("/api/v1/documents/detect")
                    .then()
                    .statusCode(200)
                    .body("detected", is(true))
                    .body("format", equalTo(sourceFormat))
                    .body("documentType", equalTo("INVOICE"))
                    .body("confidence", greaterThanOrEqualTo(0.95f));

            // 2. Parse source to capture expected canonical business fields
            JsonPath srcParsed = given()
                    .contentType("application/octet-stream")
                    .body(sourceBytes)
                    .when().post("/api/v1/documents/parse")
                    .then()
                    .statusCode(200)
                    .body("valid", is(true))
                    .extract().jsonPath();

            String expectedDocNo = srcParsed.getString("canonicalDocument.documentNumber");
            String expectedCurrency = srcParsed.getString("canonicalDocument.currencyCode");
            String expectedSeller = srcParsed.getString("canonicalDocument.seller.name");
            String expectedBuyer = srcParsed.getString("canonicalDocument.buyer.name");
            BigDecimal expectedPayable = new BigDecimal(srcParsed.getString("canonicalDocument.totals.payableAmount"));

            // 3. Convert to every target format over HTTP, then re-detect & re-parse over HTTP
            for (String targetFormat : FORMAT_SAMPLES.keySet()) {
                Response convertResp = given()
                        .contentType("application/octet-stream")
                        .queryParam("targetFormat", targetFormat)
                        .body(sourceBytes)
                        .when().post("/api/v1/documents/convert")
                        .then()
                        .statusCode(200)
                        .header("X-Source-Format", equalTo(sourceFormat))
                        .header("X-Target-Format", equalTo(targetFormat))
                        .header("X-Document-Type", equalTo("INVOICE"))
                        .header("Content-Disposition", containsString(targetFormat.toLowerCase()))
                        .extract().response();

                // verified semantics: verified=true only for lossless conversions whose
                // checked attributes all survived, with no ERROR diagnostics and no
                // invented defaults (MISSING_VALUE_DEFAULTED). A lossy pair (any LOSS_*
                // warning, e.g. UBL -> ZUGFeRD/CII or anything -> Swiss QR-bill) must
                // honestly report verified=false, never claim full verification.
                boolean headerVerified = Boolean.parseBoolean(convertResp.header("X-Conversion-Verified"));
                long headerWarnings = Long.parseLong(convertResp.header("X-Conversion-Warnings-Count"));
                long headerErrors = Long.parseLong(convertResp.header("X-Conversion-Errors-Count"));
                JsonPath detailed = given()
                        .contentType(ContentType.JSON)
                        .body(new ConversionRequestDto(
                                new String(sourceBytes, StandardCharsets.UTF_8),
                                null, targetFormat, null, null, null))
                        .when().post("/api/v1/documents/convert/detailed")
                        .then()
                        .statusCode(200)
                        .extract().jsonPath();
                List<String> diagnosticCodes = detailed.getList("diagnostics.code", String.class);
                boolean lossy = diagnosticCodes.stream().anyMatch(code -> code.startsWith("LOSS_"));
                boolean postConversionIssue = diagnosticCodes.stream()
                        .anyMatch(code -> code.startsWith("POST_CONVERSION_"));
                boolean defaulted = diagnosticCodes.contains("MISSING_VALUE_DEFAULTED");
                assertEquals(!lossy && !postConversionIssue && !defaulted
                                && detailed.getLong("errorCount") == 0,
                        detailed.getBoolean("verified"),
                        "verified semantics mismatch for " + sourceFormat + " -> " + targetFormat
                                + ": " + diagnosticCodes);
                assertEquals(detailed.getBoolean("verified"), headerVerified,
                        "X-Conversion-Verified header disagrees with detailed response for "
                                + sourceFormat + " -> " + targetFormat);
                assertEquals(detailed.getLong("warningCount"), headerWarnings,
                        "X-Conversion-Warnings-Count header disagrees with detailed response for "
                                + sourceFormat + " -> " + targetFormat);
                assertEquals(detailed.getLong("errorCount"), headerErrors,
                        "X-Conversion-Errors-Count header disagrees with detailed response for "
                                + sourceFormat + " -> " + targetFormat);
                if (!headerVerified) {
                    assertTrue(headerWarnings >= 1,
                            "verified=false must come with at least one warning for "
                                    + sourceFormat + " -> " + targetFormat);
                }
                if (headerWarnings == 0) {
                    assertTrue(headerVerified,
                            "Lossless conversion with no warnings must verify for "
                                    + sourceFormat + " -> " + targetFormat);
                }

                byte[] convertedBytes = convertResp.asByteArray();
                assertTrue(convertedBytes.length > 20,
                        "Empty output for HTTP conversion " + sourceFormat + " -> " + targetFormat);

                // Re-detect converted output via HTTP
                given()
                        .contentType("application/octet-stream")
                        .body(convertedBytes)
                        .when().post("/api/v1/documents/detect")
                        .then()
                        .statusCode(200)
                        .body("detected", is(true))
                        .body("format", equalTo(targetFormat));

                // Re-parse converted output via HTTP and verify core fields
                JsonPath targetParsed = given()
                        .contentType("application/octet-stream")
                        .body(convertedBytes)
                        .when().post("/api/v1/documents/parse")
                        .then()
                        .statusCode(200)
                        .body("valid", is(true))
                        .body("sourceFormat", equalTo(targetFormat))
                        .extract().jsonPath();

                assertEquals(expectedDocNo, targetParsed.getString("canonicalDocument.documentNumber"),
                        "Document number drifted on " + sourceFormat + " -> " + targetFormat);
                assertEquals(expectedCurrency, targetParsed.getString("canonicalDocument.currencyCode"),
                        "Currency drifted on " + sourceFormat + " -> " + targetFormat);
                assertEquals(expectedSeller, targetParsed.getString("canonicalDocument.seller.name"),
                        "Seller drifted on " + sourceFormat + " -> " + targetFormat);
                assertEquals(expectedBuyer, targetParsed.getString("canonicalDocument.buyer.name"),
                        "Buyer drifted on " + sourceFormat + " -> " + targetFormat);
                BigDecimal actualPayable = new BigDecimal(targetParsed.getString("canonicalDocument.totals.payableAmount"));
                assertEquals(0, expectedPayable.compareTo(actualPayable),
                        "Payable amount drifted on " + sourceFormat + " -> " + targetFormat);
            }
        }
    }

    @Test
    void preservesDataAcrossSixHopRichFormatConversionChainOverHttp() throws IOException {
        byte[] payload = readSample("/samples/sample-ubl-21.xml");
        List<String> hops = List.of(
                "YELLOWBILL_3",
                "ZUGFERD_CII",
                "SAP_IDOC_INVOIC",
                "UNEDIFACT_INVOIC",
                "YELLOWBILL_2",
                "UBL_21"
        );

        String expectedPrevFormat = "UBL_21";
        for (String nextFormat : hops) {
            Response resp = given()
                    .contentType("application/octet-stream")
                    .queryParam("targetFormat", nextFormat)
                    .body(payload)
                    .when().post("/api/v1/documents/convert")
                    .then()
                    .statusCode(200)
                    .header("X-Source-Format", equalTo(expectedPrevFormat))
                    .header("X-Target-Format", equalTo(nextFormat))
                    .extract().response();

            payload = resp.asByteArray();
            expectedPrevFormat = nextFormat;
        }

        // Validate final UBL 2.1 document after traversing all 6 rich formats!
        JsonPath finalDoc = given()
                .contentType("application/xml")
                .body(payload)
                .when().post("/api/v1/documents/validate")
                .then()
                .statusCode(200)
                .body("valid", is(true))
                .body("sourceFormat", equalTo("UBL_21"))
                .extract().jsonPath();

        assertEquals("INV-2026-1001", finalDoc.getString("canonicalDocument.documentNumber"));
        assertEquals("CHF", finalDoc.getString("canonicalDocument.currencyCode"));
        assertEquals("2026-11-15", finalDoc.getString("canonicalDocument.issueDate"));
        assertEquals("2026-12-15", finalDoc.getString("canonicalDocument.dueDate"));
        assertEquals("PO-2026-8841", finalDoc.getString("canonicalDocument.orderReference"));
        assertEquals("COST-CENTER-42", finalDoc.getString("canonicalDocument.buyerReference"));
        assertEquals("Alpine Cloud AG", finalDoc.getString("canonicalDocument.seller.name"));
        assertEquals("CHE-123.456.789 MWST", finalDoc.getString("canonicalDocument.seller.taxRegistrations[0].id"));
        assertEquals("Helvetia Retail GmbH", finalDoc.getString("canonicalDocument.buyer.name"));
        assertEquals("CH4431999123000889012", finalDoc.getString("canonicalDocument.paymentMeans.bankAccount.iban"));
        assertEquals("210000000003139471430009017", finalDoc.getString("canonicalDocument.paymentMeans.paymentReference"));
        assertEquals(2, finalDoc.getList("canonicalDocument.lineItems").size());
        assertEquals(0, new BigDecimal("1000.00").compareTo(new BigDecimal(finalDoc.getString("canonicalDocument.totals.taxExclusiveAmount"))));
        assertEquals(0, new BigDecimal("81.00").compareTo(new BigDecimal(finalDoc.getString("canonicalDocument.totals.taxTotalAmount"))));
        assertEquals(0, new BigDecimal("1081.00").compareTo(new BigDecimal(finalDoc.getString("canonicalDocument.totals.payableAmount"))));
    }

    @Test
    void handlesLossyHopThroughSwissQrBillAndSwicoS1RecoveryOverHttp() throws IOException {
        String yb3 = new String(readSample("/samples/sample-yellowbill-3.xml"), StandardCharsets.UTF_8);

        // Hop 1: Yellowbill 3 -> Swiss QR-bill via detailed JSON endpoint
        JsonPath qrResp = given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(yb3, null, "SWISS_QR_BILL", null, null, "yb3.xml"))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("YELLOWBILL_3"))
                .body("targetFormat", equalTo("SWISS_QR_BILL"))
                .body("diagnostics.code", hasItem("LOSS_LINE_ITEMS"))
                .body("diagnostics.code", hasItem("LOSS_TAX_BREAKDOWN"))
                .body("diagnostics.code", hasItem("LOSS_BILLING_PERIOD"))
                .body("outputText", containsString("//S1/10/YB3-2026-4004"))
                .extract().jsonPath();

        String qrPayload = qrResp.getString("outputText");
        assertNotNull(qrPayload);

        // Hop 2: Swiss QR-bill -> UBL 2.1 via detailed JSON Base64 endpoint
        String qrBase64 = Base64.getEncoder().encodeToString(qrPayload.getBytes(StandardCharsets.UTF_8));
        given()
                .contentType(ContentType.JSON)
                .body(new ConversionRequestDto(null, qrBase64, "UBL_21", null, null, null))
                .when().post("/api/v1/documents/convert/detailed")
                .then()
                .statusCode(200)
                .body("sourceFormat", equalTo("SWISS_QR_BILL"))
                .body("targetFormat", equalTo("UBL_21"))
                .body("diagnostics.code", hasItem("SYNTHESIZED_SUMMARY_LINE"))
                .body("canonicalDocument.documentNumber", equalTo("YB3-2026-4004"))
                .body("canonicalDocument.issueDate", equalTo("2026-11-20"))
                .body("canonicalDocument.dueDate", equalTo("2026-12-20"))
                .body("canonicalDocument.buyerReference", equalTo("DEPT-RND"))
                .body("canonicalDocument.seller.taxRegistrations[0].id", equalTo("CHE-444.555.666 MWST"))
                .body("canonicalDocument.totals.payableAmount", is(1081.00f))
                .body("outputText", containsString("urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"));
    }

    @Test
    void supportsAllFormatAliasesAndMultipartUploadEndpoint() throws IOException {
        byte[] ubl = readSample("/samples/sample-ubl-21.xml");
        Map<String, String> aliasToCanonical = new LinkedHashMap<>() {{
            put("yb2", "YELLOWBILL_2");
            put("yb3", "YELLOWBILL_3");
            put("ubi", "UBL_21");
            put("peppol", "UBL_21");
            put("zugferd", "ZUGFERD_CII");
            put("facturx", "ZUGFERD_CII");
            put("idoc", "SAP_IDOC_INVOIC");
            put("unedi", "UNEDIFACT_INVOIC");
            put("qrbill", "SWISS_QR_BILL");
            put("spc", "SWISS_QR_BILL");
        }};

        for (Map.Entry<String, String> entry : aliasToCanonical.entrySet()) {
            given()
                    .multiPart("file", "invoice.xml", ubl, "application/xml")
                    .multiPart("targetFormat", entry.getKey())
                    .when().post("/api/v1/documents/convert/upload")
                    .then()
                    .statusCode(200)
                    .body("sourceFormat", equalTo("UBL_21"))
                    .body("targetFormat", equalTo(entry.getValue()))
                    .body("outputBase64", notNullValue());
        }
    }

    private byte[] readSample(String path) throws IOException {
        try (InputStream is = getClass().getResourceAsStream(path)) {
            assertNotNull(is, "Missing sample fixture: " + path);
            return is.readAllBytes();
        }
    }
}
