package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Invented identity defaults and type/category collapse must never be
 * silent: a missing document number, issue date, currency, line id/name,
 * party id or item-id scheme warns MISSING_VALUE_DEFAULTED when a writer
 * invents one; an unknown document type or tax category code warns
 * LOSS_TYPE_CODE / LOSS_TAX_CATEGORY when it collapses to 380 / S; and a
 * type or category a target format cannot carry warns instead of silently
 * becoming a plain invoice / standard-rated. Wire values are unchanged.
 * Plain unit tests, no Quarkus needed.
 */
class InventedDefaultsWarningsTest {

    private final UblInvoiceCodec ubl = new UblInvoiceCodec();
    private final ZugferdCiiCodec cii = new ZugferdCiiCodec();
    private final Yellowbill2Codec yellowbill2 = new Yellowbill2Codec();
    private final Yellowbill3Codec yellowbill3 = new Yellowbill3Codec();
    private final SapIdocInvoicCodec sap = new SapIdocInvoicCodec();
    private final UnEdifactInvoicCodec edifact = new UnEdifactInvoicCodec();
    private final SwissQrBillCodec swissQr = new SwissQrBillCodec();

    @Test
    void serializingMissingIdentityWarnsAndStillWritesDefaults() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                // documentNumber, issueDate and currencyCode deliberately missing
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(line(null, null, TaxCategory.STANDARD, "8.10"))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("100.00"), new BigDecimal("8.10"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(totals("108.10"))
                .build();

        SerializeResult out = ubl.serialize(invoice);
        String xml = new String(out.content(), StandardCharsets.UTF_8);

        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "documentNumber");
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "issueDate");
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "currencyCode");
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "lineItems[0].id");
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "lineItems[0].name");
        // Wire values unchanged: the invented defaults are still written.
        assertTrue(xml.contains("INV-UNKNOWN"), xml);
        assertTrue(xml.contains("CHF"), xml);
        assertTrue(xml.contains(">Item<"), xml);
        assertTrue(xml.contains(LocalDate.now().toString()), xml);
    }

    @Test
    void parsingMissingCurrencyNumberAndDateWarns() {
        String xml = """
                <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                         xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
                         xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
                  <cbc:InvoiceTypeCode>380</cbc:InvoiceTypeCode>
                </Invoice>
                """;
        ParseResult<CanonicalInvoice> result = ubl.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertEquals("CHF", result.document().currencyCode(), "currency default is unchanged");
        assertWarning(result.diagnostics(), "MISSING_VALUE_DEFAULTED", "currencyCode");
        assertWarning(result.diagnostics(), "MISSING_VALUE_DEFAULTED", "documentNumber");
        assertWarning(result.diagnostics(), "MISSING_VALUE_DEFAULTED", "issueDate");
    }

    @Test
    void unknownTypeCodeCollapsesTo380WithWarning() {
        String xml = """
                <CrossIndustryInvoice>
                  <ExchangedDocument>
                    <ID>INV-999</ID>
                    <TypeCode>999</TypeCode>
                    <IssueDateTime><DateTimeString format="102">20261115</DateTimeString></IssueDateTime>
                  </ExchangedDocument>
                </CrossIndustryInvoice>
                """;
        ParseResult<CanonicalInvoice> result = cii.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertEquals(InvoiceTypeCode.COMMERCIAL_INVOICE, result.document().typeCode());
        assertWarning(result.diagnostics(), "LOSS_TYPE_CODE", "typeCode");
    }

    @Test
    void blankTypeCodeDefaultsTo380WithWarning() {
        String xml = """
                <CrossIndustryInvoice>
                  <ExchangedDocument>
                    <ID>INV-BLANK</ID>
                    <IssueDateTime><DateTimeString format="102">20261115</DateTimeString></IssueDateTime>
                  </ExchangedDocument>
                </CrossIndustryInvoice>
                """;
        ParseResult<CanonicalInvoice> result = cii.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertEquals(InvoiceTypeCode.COMMERCIAL_INVOICE, result.document().typeCode());
        assertWarning(result.diagnostics(), "MISSING_VALUE_DEFAULTED", "typeCode");
    }

    @Test
    void yellowbill2UnknownDocumentTypeCollapsesWithWarning() {
        String xml = """
                <Envelope type="ybInvoice">
                  <Header><From>Seller</From><To>Buyer</To><Version>2.0</Version></Header>
                  <Body><Bill><Header>
                    <DocumentType>DEBITNOTE</DocumentType>
                    <DocumentID>YB2-1</DocumentID>
                    <DocumentDate>2026-11-15</DocumentDate>
                    <Currency>CHF</Currency>
                  </Header></Bill></Body>
                </Envelope>
                """;
        ParseResult<CanonicalInvoice> result = yellowbill2.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertEquals(InvoiceTypeCode.COMMERCIAL_INVOICE, result.document().typeCode());
        assertWarning(result.diagnostics(), "LOSS_TYPE_CODE", "typeCode");
    }

    @Test
    void unknownTaxCategoryCollapsesToStandardWithWarning() {
        String xml = """
                <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                         xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
                         xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
                  <cbc:ID>INV-CAT-1</cbc:ID>
                  <cbc:IssueDate>2026-11-15</cbc:IssueDate>
                  <cbc:InvoiceTypeCode>380</cbc:InvoiceTypeCode>
                  <cbc:DocumentCurrencyCode>CHF</cbc:DocumentCurrencyCode>
                  <cac:TaxTotal>
                    <cbc:TaxAmount currencyID="CHF">0.00</cbc:TaxAmount>
                    <cac:TaxSubtotal>
                      <cbc:TaxableAmount currencyID="CHF">100.00</cbc:TaxableAmount>
                      <cbc:TaxAmount currencyID="CHF">0.00</cbc:TaxAmount>
                      <cac:TaxCategory><cbc:ID>XX</cbc:ID><cbc:Percent>0.00</cbc:Percent></cac:TaxCategory>
                    </cac:TaxSubtotal>
                  </cac:TaxTotal>
                </Invoice>
                """;
        ParseResult<CanonicalInvoice> result = ubl.parse(
                xml.getBytes(StandardCharsets.UTF_8), DocumentType.INVOICE);

        assertEquals(TaxCategory.STANDARD, result.document().taxSubtotals().getFirst().category());
        assertWarning(result.diagnostics(), "LOSS_TAX_CATEGORY", "taxSubtotals[0].category");
    }

    @Test
    void debitNoteToYellowbill2SapAndSwissQrWarnsTypeCollapse() {
        CanonicalInvoice debit = completeInvoice(InvoiceTypeCode.DEBIT_NOTE,
                TaxCategory.STANDARD, "8.10");

        assertWarning(yellowbill2.serialize(debit).diagnostics(), "LOSS_TYPE_CODE", "typeCode");
        assertWarning(sap.serialize(debit).diagnostics(), "LOSS_TYPE_CODE", "typeCode");
        assertWarning(swissQr.serialize(debit).diagnostics(), "LOSS_TYPE_CODE", "typeCode");

        // Commercial invoices and credit notes are expressible: no collapse warning.
        CanonicalInvoice commercial = completeInvoice(InvoiceTypeCode.COMMERCIAL_INVOICE,
                TaxCategory.STANDARD, "8.10");
        assertNoWarning(yellowbill2.serialize(commercial).diagnostics(), "LOSS_TYPE_CODE", "typeCode");
        assertNoWarning(sap.serialize(commercial).diagnostics(), "LOSS_TYPE_CODE", "typeCode");
        assertNoWarning(swissQr.serialize(commercial).diagnostics(), "LOSS_TYPE_CODE", "typeCode");
    }

    @Test
    void exemptCategoryToSapAndYellowbill2WarnsCategoryCollapse() {
        CanonicalInvoice exempt = completeInvoice(InvoiceTypeCode.COMMERCIAL_INVOICE,
                TaxCategory.EXEMPT, "0.00");

        assertWarning(sap.serialize(exempt).diagnostics(), "LOSS_TAX_CATEGORY", "taxSubtotals[0].category");
        assertWarning(sap.serialize(exempt).diagnostics(), "LOSS_TAX_CATEGORY", "lineItems[0].taxCategory");
        assertWarning(yellowbill2.serialize(exempt).diagnostics(), "LOSS_TAX_CATEGORY",
                "taxSubtotals[0].category");

        CanonicalInvoice standard = completeInvoice(InvoiceTypeCode.COMMERCIAL_INVOICE,
                TaxCategory.STANDARD, "8.10");
        assertNoWarning(sap.serialize(standard).diagnostics(), "LOSS_TAX_CATEGORY", "taxSubtotals[0].category");
    }

    @Test
    void nullCategorySubtotalSerializesAsStandardWithWarningInsteadOfNpe() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("INV-NULLCAT-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(line("1", "Consulting", TaxCategory.STANDARD, "8.10"))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("100.00"), new BigDecimal("8.10"),
                        null, new BigDecimal("8.10"), null))
                .totals(totals("108.10"))
                .build();

        for (SerializeResult out : List.of(ubl.serialize(invoice), cii.serialize(invoice),
                yellowbill3.serialize(invoice), sap.serialize(invoice), edifact.serialize(invoice))) {
            assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "taxSubtotals[0].category");
        }
        assertTrue(new String(sap.serialize(invoice).content(), StandardCharsets.UTF_8)
                .contains("<MWSKZ>S</MWSKZ>"));
        assertTrue(new String(edifact.serialize(invoice).content(), StandardCharsets.UTF_8)
                .contains("+S'"));
    }

    @Test
    void inventedPartyIdsAndEnvelopeNamesWarn() {
        CanonicalInvoice noParties = CanonicalInvoice.builder()
                .documentNumber("INV-NOPARTY-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("EUR")
                .addLineItem(line("1", "Consulting", TaxCategory.STANDARD, "8.10"))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("100.00"), new BigDecimal("8.10"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(totals("108.10"))
                .build();

        SerializeResult sapOut = sap.serialize(noParties);
        assertWarning(sapOut.diagnostics(), "MISSING_VALUE_DEFAULTED", "seller.partyId");
        assertWarning(sapOut.diagnostics(), "MISSING_VALUE_DEFAULTED", "buyer.partyId");
        assertTrue(new String(sapOut.content(), StandardCharsets.UTF_8).contains("SENDER"));

        SerializeResult ediOut = edifact.serialize(noParties);
        assertWarning(ediOut.diagnostics(), "MISSING_VALUE_DEFAULTED", "seller.partyId");
        assertWarning(ediOut.diagnostics(), "MISSING_VALUE_DEFAULTED", "buyer.partyId");

        SerializeResult yb2Out = yellowbill2.serialize(noParties);
        assertWarning(yb2Out.diagnostics(), "MISSING_VALUE_DEFAULTED", "seller.name");
        assertWarning(yb2Out.diagnostics(), "MISSING_VALUE_DEFAULTED", "buyer.name");
        assertTrue(new String(yb2Out.content(), StandardCharsets.UTF_8).contains("Unknown"));
    }

    @Test
    void assumedStandardItemIdSchemeWarns() {
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("INV-GTIN-1")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Widget", null, BigDecimal.ONE, "C62",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("100.00"),
                        null, null, "7640123456789", TaxCategory.STANDARD,
                        new BigDecimal("8.10"), List.of(), null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("100.00"), new BigDecimal("8.10"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(totals("108.10"))
                .build();

        SerializeResult out = ubl.serialize(invoice);
        assertWarning(out.diagnostics(), "MISSING_VALUE_DEFAULTED", "lineItems[0].standardItemId");
        assertTrue(new String(out.content(), StandardCharsets.UTF_8).contains("schemeID=\"0160\""));
    }

    private static CanonicalInvoice completeInvoice(InvoiceTypeCode type, TaxCategory category, String rate) {
        BigDecimal tax = new BigDecimal("100.00").multiply(new BigDecimal(rate))
                .divide(new BigDecimal("100"));
        return CanonicalInvoice.builder()
                .documentNumber("INV-COMPLETE-1")
                .typeCode(type)
                .issueDate(LocalDate.of(2026, 11, 15))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, null,
                        PaymentMeans.REF_TYPE_NON,
                        new BankAccount("CH9300762011623852957", null, "Seller AG", null), null))
                .addLineItem(line("1", "Consulting", category, rate))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("100.00"), tax,
                        category, new BigDecimal(rate), null))
                .totals(new MonetaryTotals(new BigDecimal("100.00"), null, null, new BigDecimal("100.00"),
                        tax, new BigDecimal("100.00").add(tax), null, null,
                        new BigDecimal("100.00").add(tax)))
                .build();
    }

    private static LineItem line(String id, String name, TaxCategory category, String rate) {
        return new LineItem(id, name, null, BigDecimal.ONE, "C62",
                new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("100.00"),
                null, null, null, category, new BigDecimal(rate), List.of(), null);
    }

    private static MonetaryTotals totals(String payable) {
        return new MonetaryTotals(new BigDecimal("100.00"), null, null, new BigDecimal("100.00"),
                new BigDecimal("8.10"), new BigDecimal(payable), null, null, new BigDecimal(payable));
    }

    private static void assertWarning(List<ConversionDiagnostic> diagnostics, String code, String fieldPath) {
        assertTrue(diagnostics.stream().anyMatch(d -> code.equals(d.code())
                        && fieldPath.equals(d.fieldPath())
                        && d.severity() == DiagnosticSeverity.WARNING),
                "expected WARNING " + code + " at " + fieldPath + " in " + diagnostics);
    }

    private static void assertNoWarning(List<ConversionDiagnostic> diagnostics, String code, String fieldPath) {
        assertTrue(diagnostics.stream().noneMatch(d -> code.equals(d.code())
                        && fieldPath.equals(d.fieldPath())),
                "unexpected " + code + " at " + fieldPath + " in " + diagnostics);
    }
}
