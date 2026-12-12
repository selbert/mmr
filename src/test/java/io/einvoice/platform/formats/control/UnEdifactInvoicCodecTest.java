package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Message boundaries, DTM format codes, PRI qualifiers and header
 * MOA/ALC handling for the UN/EDIFACT INVOIC codec. Plain unit test.
 */
class UnEdifactInvoicCodecTest {

    private final UnEdifactInvoicCodec codec = new UnEdifactInvoicCodec();

    private static final String HEADER = """
            UNA:+.? '
            UNB+UNOC:3+SENDER+RECEIVER+261125:1030+1'
            UNH+1+INVOIC:D:96A:UN'
            BGM+380+EDI-1+9'
            """;

    private static final String PARTIES = """
            NAD+SU+++Seller AG+Street 1+Zurich++8001+CH'
            NAD+BY+++Buyer AG+Street 2+Bern++3001+CH'
            CUX+2:CHF:4'
            """;

    private ParseResult<CanonicalInvoice> parse(String edi) {
        return codec.parse(edi.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);
    }

    private static boolean hasCode(ParseResult<CanonicalInvoice> result, String code) {
        return result.diagnostics().stream().anyMatch(d -> code.equals(d.code()));
    }

    @Test
    void rejectsMultiMessageInterchangeInsteadOfMerging() {
        String edi = HEADER + "DTM+137:20261125:102'\n" + PARTIES + """
                LIN+1'
                IMD+F++:::Item'
                QTY+47:1:C62'
                MOA+203:100.00'
                PRI+AAA:100.00'
                UNS+S'
                MOA+79:100.00'
                MOA+9:100.00'
                UNT+15+1'
                UNH+2+INVOIC:D:96A:UN'
                BGM+380+EDI-2+9'
                DTM+137:20261126:102'
                UNT+4+2'
                UNZ+2+1'
                """;
        ConversionException e = assertThrows(ConversionException.class, () -> parse(edi));
        assertEquals(422, e.httpStatus());
        assertEquals("EDIFACT_MULTIPLE_MESSAGES", e.errorCode());
    }

    @Test
    void honorsDtmDatetimeFormatCodes() {
        String edi = HEADER + """
                DTM+137:202611251030:203'
                DTM+13:261225:101'
                DTM+35:20261125103000:204'
                """ + PARTIES + """
                LIN+1'
                IMD+F++:::Item'
                QTY+47:1:C62'
                MOA+203:100.00'
                PRI+AAA:100.00'
                UNS+S'
                MOA+79:100.00'
                MOA+9:100.00'
                UNT+18+1'
                UNZ+1+1'
                """;
        CanonicalInvoice invoice = parse(edi).document();
        assertEquals(LocalDate.of(2026, 11, 25), invoice.issueDate());
        assertEquals(LocalDate.of(2026, 12, 25), invoice.dueDate());
        assertEquals(LocalDate.of(2026, 11, 25), invoice.taxPointDate());
    }

    @Test
    void warnsOnUnsupportedDtmFormatInsteadOfDroppingSilently() {
        String edi = HEADER + "DTM+137:2026-W48:616'\n" + PARTIES + """
                LIN+1'
                IMD+F++:::Item'
                QTY+47:1:C62'
                MOA+203:100.00'
                PRI+AAA:100.00'
                UNS+S'
                MOA+79:100.00'
                MOA+9:100.00'
                UNT+15+1'
                UNZ+1+1'
                """;
        assertTrue(hasCode(parse(edi), "EDIFACT_DTM_FORMAT_UNSUPPORTED"));
    }

    @Test
    void convertsGrossPriceToNetUsingLineTaxRate() {
        String edi = HEADER + "DTM+137:20261125:102'\n" + PARTIES + """
                LIN+1'
                IMD+F++:::Item'
                QTY+47:2:C62'
                MOA+203:200.00'
                PRI+AAB:108.10'
                TAX+7+VAT+++:::8.10+S'
                UNS+S'
                MOA+79:200.00'
                MOA+9:216.20'
                UNT+16+1'
                UNZ+1+1'
                """;
        ParseResult<CanonicalInvoice> result = parse(edi);
        assertEquals(0, new BigDecimal("100.0000")
                .compareTo(result.document().lineItems().getFirst().unitPrice()));
        assertTrue(hasCode(result, "EDIFACT_GROSS_PRICE_CONVERTED_TO_NET"));
    }

    @Test
    void netPriceWinsOverGrossAndUnknownQualifierWarns() {
        String edi = HEADER + "DTM+137:20261125:102'\n" + PARTIES + """
                LIN+1'
                IMD+F++:::Item'
                QTY+47:1:C62'
                MOA+203:100.00'
                PRI+AAB:108.10'
                PRI+AAA:100.00'
                PRI+AAE:999.00'
                UNS+S'
                MOA+79:100.00'
                MOA+9:108.10'
                UNT+17+1'
                UNZ+1+1'
                """;
        ParseResult<CanonicalInvoice> result = parse(edi);
        assertEquals(0, new BigDecimal("100.00")
                .compareTo(result.document().lineItems().getFirst().unitPrice()));
        assertTrue(hasCode(result, "EDIFACT_PRICE_QUALIFIER_IGNORED"));
    }

    @Test
    void parsesHeaderMoaAndDocumentAlc() {
        String edi = HEADER + "DTM+137:20261125:102'\n" + PARTIES + """
                MOA+79:90.00'
                MOA+176:7.29'
                MOA+9:97.29'
                ALC+A++++95'
                PCD+3:10.00'
                MOA+204:10.00'
                LIN+1'
                IMD+F++:::Item'
                QTY+47:1:C62'
                MOA+203:100.00'
                PRI+AAA:100.00'
                ALC+C'
                MOA+8:5.00'
                UNS+S'
                UNT+21+1'
                UNZ+1+1'
                """;
        CanonicalInvoice invoice = parse(edi).document();
        assertEquals(0, new BigDecimal("90.00").compareTo(invoice.totals().taxExclusiveAmount()));
        assertEquals(0, new BigDecimal("97.29").compareTo(invoice.totals().payableAmount()));
        assertEquals(1, invoice.allowancesCharges().size());
        assertEquals(0, new BigDecimal("10.00")
                .compareTo(invoice.allowancesCharges().getFirst().amount()));
        assertEquals(0, new BigDecimal("10.00").compareTo(invoice.totals().allowanceTotalAmount()));
        assertEquals(1, invoice.lineItems().getFirst().allowancesCharges().size());
        assertTrue(invoice.lineItems().getFirst().allowancesCharges().getFirst().chargeIndicator());
    }

    @Test
    void allowanceChargeRoundTripsThroughSerialize() {
        String edi = HEADER + "DTM+137:20261125:102'\n" + PARTIES + """
                ALC+A++++95'
                MOA+204:10.00'
                LIN+1'
                IMD+F++:::Item'
                QTY+47:1:C62'
                MOA+203:100.00'
                PRI+AAA:100.00'
                TAX+7+VAT+++:::8.10+S'
                UNS+S'
                MOA+79:90.00'
                MOA+176:7.29'
                MOA+77:97.29'
                MOA+9:97.29'
                TAX+7+VAT+++:::8.10+S'
                MOA+125:90.00'
                MOA+124:7.29'
                UNT+24+1'
                UNZ+1+1'
                """;
        CanonicalInvoice first = parse(edi).document();
        String out = new String(codec.serialize(first).content(), StandardCharsets.UTF_8);
        CanonicalInvoice second = parse(out).document();
        assertEquals(1, second.allowancesCharges().size());
        assertEquals(0, new BigDecimal("10.00")
                .compareTo(second.allowancesCharges().getFirst().amount()));
        assertEquals("95", second.allowancesCharges().getFirst().reasonCode());
    }
}
