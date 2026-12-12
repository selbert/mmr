package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.conversion.entity.SerializeResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fail-closed behaviour for Swiss QR-bill serialization: no placeholder
 * IBAN, no invented QRR/SCOR reference, no credit note / negative amount.
 * Plain unit test, no Quarkus needed.
 */
class SwissQrBillCodecTest {

    private static final String QR_IBAN = "CH4431999123000889012";
    private static final String VALID_QRR = "210000000003139471430009017";
    private static final String STANDARD_IBAN = "CH9300762011623852957";
    private static final String VALID_SCOR = "RF18539007547034";

    private final SwissQrBillCodec codec = new SwissQrBillCodec();

    @Test
    void rejectsMissingIbanInsteadOfUsingPlaceholder() {
        CanonicalInvoice invoice = invoiceWith(QR_IBAN, VALID_QRR, null);
        // Remove the IBAN entirely
        CanonicalInvoice noIban = rebuild(invoice, null, VALID_QRR);

        ConversionException ex = assertThrows(ConversionException.class,
                () -> codec.serialize(noIban));
        assertEquals(422, ex.httpStatus());
        assertEquals("SWISS_QR_MISSING_IBAN", ex.errorCode());
    }

    @Test
    void rejectsInvalidIban() {
        CanonicalInvoice invoice = rebuild(invoiceWith(QR_IBAN, VALID_QRR, null),
                "CH9300762011623852958", VALID_QRR);

        ConversionException ex = assertThrows(ConversionException.class,
                () -> codec.serialize(invoice));
        assertEquals(422, ex.httpStatus());
        assertEquals("SWISS_QR_INVALID_IBAN", ex.errorCode());
    }

    @Test
    void rejectsCreditNoteInsteadOfEmittingOpenAmountBill() {
        CanonicalInvoice creditNote = CanonicalInvoice.builder()
                .documentNumber("CN-2026-9001")
                .typeCode(InvoiceTypeCode.CREDIT_NOTE)
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, VALID_QRR,
                        PaymentMeans.REF_TYPE_QRR, new BankAccount(QR_IBAN, null, "Seller AG", null), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null,
                        new BigDecimal("200.00"), new BigDecimal("16.20"), new BigDecimal("216.20"),
                        null, null, new BigDecimal("216.20")))
                .build();

        ConversionException ex = assertThrows(ConversionException.class,
                () -> codec.serialize(creditNote));
        assertEquals(422, ex.httpStatus());
        assertEquals("SWISS_QR_CREDIT_NOTE_UNSUPPORTED", ex.errorCode());
    }

    @Test
    void rejectsQrIbanWithInvalidQrrInsteadOfGeneratingOne() {
        CanonicalInvoice invoice = invoiceWith(QR_IBAN, "210000000003139471430009018", null);

        ConversionException ex = assertThrows(ConversionException.class,
                () -> codec.serialize(invoice));
        assertEquals(422, ex.httpStatus());
        assertEquals("SWISS_QR_INVALID_QRR", ex.errorCode());
    }

    @Test
    void rejectsNonScorReferenceWithStandardIbanInsteadOfGeneratingScor() {
        CanonicalInvoice invoice = invoiceWith(STANDARD_IBAN, "MULTI-VAT-55", null);

        ConversionException ex = assertThrows(ConversionException.class,
                () -> codec.serialize(invoice));
        assertEquals(422, ex.httpStatus());
        assertEquals("SWISS_QR_INVALID_REFERENCE", ex.errorCode());
    }

    @Test
    void acceptsValidQrIbanWithValidQrr() {
        SerializeResult result = codec.serialize(invoiceWith(QR_IBAN, VALID_QRR, null));
        String payload = new String(result.content(), StandardCharsets.UTF_8);
        assertTrue(payload.contains(QR_IBAN));
        assertTrue(payload.contains("QRR\r\n" + VALID_QRR));
        // The old placeholder IBAN must never appear in a QR-bill for a
        // different creditor IBAN.
        assertFalse(payload.contains("CH9300762011623852957"));
    }

    @Test
    void acceptsValidScorWithStandardIbanAndBlankReferenceAsNon() {
        SerializeResult scor = codec.serialize(invoiceWith(STANDARD_IBAN, VALID_SCOR, null));
        String scorPayload = new String(scor.content(), StandardCharsets.UTF_8);
        assertTrue(scorPayload.contains("SCOR\r\n" + VALID_SCOR));

        SerializeResult non = codec.serialize(invoiceWith(STANDARD_IBAN, null, null));
        String nonPayload = new String(non.content(), StandardCharsets.UTF_8);
        assertTrue(nonPayload.contains("NON\r\n"));
    }

    private CanonicalInvoice invoiceWith(String iban, String reference, String refType) {
        return CanonicalInvoice.builder()
                .documentNumber("INV-2026-1001")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 20))
                .dueDate(LocalDate.of(2026, 12, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, reference,
                        refType, iban == null ? null : new BankAccount(iban, null, "Seller AG", null), null))
                .totals(new MonetaryTotals(new BigDecimal("1000.00"), null, null,
                        new BigDecimal("1000.00"), new BigDecimal("81.00"), new BigDecimal("1081.00"),
                        null, null, new BigDecimal("1081.00")))
                .build();
    }

    private CanonicalInvoice rebuild(CanonicalInvoice invoice, String iban, String reference) {
        return CanonicalInvoice.builder()
                .documentNumber(invoice.documentNumber())
                .typeCode(invoice.typeCode())
                .issueDate(invoice.issueDate())
                .dueDate(invoice.dueDate())
                .currencyCode(invoice.currencyCode())
                .seller(invoice.seller())
                .buyer(invoice.buyer())
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, reference,
                        invoice.paymentMeans() != null ? invoice.paymentMeans().referenceType() : null,
                        iban == null ? null : new BankAccount(iban, null, "Seller AG", null), null))
                .totals(invoice.totals())
                .build();
    }
}
