package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SAP IDoc must not fabricate data: no seller article number invented from
 * the line id, and derived tax basis / unit price must be flagged with a
 * diagnostic instead of passing as source data. Plain unit tests.
 */
class SapIdocInvoicCodecTest {

    private final SapIdocInvoicCodec sap = new SapIdocInvoicCodec();

    private static CanonicalInvoice invoiceWithSellerItemId(String sellerItemId) {
        return CanonicalInvoice.builder()
                .documentNumber("INV-2026-2001")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Alpine Cloud AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("200.00"),
                        sellerItemId, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"),
                        List.of(), null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("200.00"), new BigDecimal("16.20"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null,
                        new BigDecimal("200.00"), new BigDecimal("16.20"),
                        new BigDecimal("216.20"), null, null, new BigDecimal("216.20")))
                .build();
    }

    private ParseResult<CanonicalInvoice> roundTrip(CanonicalInvoice invoice) {
        byte[] xml = sap.serialize(invoice).content();
        return sap.parse(xml, DocumentType.INVOICE);
    }

    private static boolean hasDiagnostic(List<ConversionDiagnostic> diagnostics, String code, String fieldPath) {
        return diagnostics.stream()
                .anyMatch(d -> code.equals(d.code()) && fieldPath.equals(d.fieldPath()));
    }

    @Test
    void missingSellerItemIdIsNotFabricatedFromLineId() {
        byte[] xml = sap.serialize(invoiceWithSellerItemId(null)).content();
        String text = new String(xml, StandardCharsets.UTF_8);
        assertFalse(text.contains("<IDTNR>"), "no IDTNR may be written without a seller item id:\n" + text);

        ParseResult<CanonicalInvoice> parsed = sap.parse(xml, DocumentType.INVOICE);
        assertNull(parsed.document().lineItems().getFirst().sellerItemId());
        assertEquals("Consulting", parsed.document().lineItems().getFirst().name());
    }

    @Test
    void presentSellerItemIdRoundTrips() {
        ParseResult<CanonicalInvoice> parsed = roundTrip(invoiceWithSellerItemId("SKU-42"));
        assertEquals("SKU-42", parsed.document().lineItems().getFirst().sellerItemId());
    }

    @Test
    void derivedTaxBasisIsWarned() {
        // E1EDK04 carries rate + tax amount only, so the basis is derived.
        ParseResult<CanonicalInvoice> parsed = roundTrip(invoiceWithSellerItemId("SKU-42"));
        TaxSubtotal ts = parsed.document().taxSubtotals().getFirst();
        assertEquals(0, new BigDecimal("200.00").compareTo(ts.taxableAmount()));
        assertTrue(hasDiagnostic(parsed.diagnostics(), "MISSING_VALUE_DEFAULTED",
                "taxSubtotals[0].taxableAmount"), parsed.diagnostics().toString());
    }

    @Test
    void zeroRateTaxBasisIsLeftEmptyInsteadOfHeaderNet() {
        String xml = """
                <INVOIC02><IDOC BEGIN="1">
                  <EDI_DC40 SEGMENT="1"><IDOCTYP>INVOIC02</IDOCTYP><MESTYP>INVOIC</MESTYP></EDI_DC40>
                  <E1EDK01 SEGMENT="1"><CURCY>CHF</CURCY><BELNR>INV-1</BELNR></E1EDK01>
                  <E1EDK04 SEGMENT="1"><MWSKZ>Z</MWSKZ><MSATZ>0.00</MSATZ><MWSBT>0.00</MWSBT></E1EDK04>
                  <E1EDK04 SEGMENT="1"><MWSKZ>S</MWSKZ><MSATZ>8.10</MSATZ><MWSBT>8.10</MWSBT></E1EDK04>
                  <E1EDS01 SEGMENT="1"><SUMID>010</SUMID><SUMME>300.00</SUMME></E1EDS01>
                </IDOC></INVOIC02>
                """;
        ParseResult<CanonicalInvoice> parsed = sap.parse(xml.getBytes(StandardCharsets.UTF_8),
                DocumentType.INVOICE);
        // Header net (300.00) must not be substituted as the zero-rate basis.
        assertNull(parsed.document().taxSubtotals().get(0).taxableAmount());
        assertTrue(hasDiagnostic(parsed.diagnostics(), "MISSING_NUMERIC_VALUE",
                "taxSubtotals[0].taxableAmount"), parsed.diagnostics().toString());
        assertEquals(0, new BigDecimal("100.00")
                .compareTo(parsed.document().taxSubtotals().get(1).taxableAmount()));
    }

    @Test
    void derivedUnitPriceIsWarned() {
        String xml = """
                <INVOIC02><IDOC BEGIN="1">
                  <EDI_DC40 SEGMENT="1"><IDOCTYP>INVOIC02</IDOCTYP><MESTYP>INVOIC</MESTYP></EDI_DC40>
                  <E1EDK01 SEGMENT="1"><CURCY>CHF</CURCY><BELNR>INV-1</BELNR></E1EDK01>
                  <E1EDP01 SEGMENT="1">
                    <POSEX>1</POSEX><MENGE>4</MENGE><MENEE>C62</MENEE><NETWR>100.00</NETWR>
                  </E1EDP01>
                </IDOC></INVOIC02>
                """;
        ParseResult<CanonicalInvoice> parsed = sap.parse(xml.getBytes(StandardCharsets.UTF_8),
                DocumentType.INVOICE);
        assertEquals(0, new BigDecimal("25.00")
                .compareTo(parsed.document().lineItems().getFirst().unitPrice()));
        assertTrue(hasDiagnostic(parsed.diagnostics(), "MISSING_VALUE_DEFAULTED",
                "lineItems[0].unitPrice"), parsed.diagnostics().toString());
    }
}
