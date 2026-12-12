package io.einvoice.platform.conversion.control;

import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.Contact;
import io.einvoice.platform.documents.entity.DocumentReference;
import io.einvoice.platform.documents.entity.ElectronicAddress;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.documents.entity.PaymentTerms;
import io.einvoice.platform.documents.entity.TaxRegistration;
import io.einvoice.platform.formats.control.SwissQrBillCodec;
import io.einvoice.platform.formats.control.UblInvoiceCodec;
import io.einvoice.platform.formats.control.ZugferdCiiCodec;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CapabilityLossAnalyzerTest {

    private final CapabilityLossAnalyzer analyzer = new CapabilityLossAnalyzer();

    private CanonicalInvoice richInvoice() {
        Party seller = new Party("Seller AG", null, null,
                new ElectronicAddress("0088", "7601000000001"),
                List.of(TaxRegistration.vat("CHE-123.456.789 MWST")), null,
                new Contact("Seller Contact", "+41 44 000 00 00", "seller@example.ch"));
        Party buyer = new Party("Buyer GmbH", null, null,
                new ElectronicAddress("0088", "7601000000002"),
                List.of(TaxRegistration.vat("CHE-987.654.321 MWST")), null,
                new Contact("Buyer Contact", "+41 44 111 11 11", "buyer@example.ch"));
        return CanonicalInvoice.builder()
                .documentNumber("INV-2026-1")
                .issueDate(LocalDate.of(2026, 12, 1))
                .dueDate(LocalDate.of(2026, 12, 31))
                .taxPointDate(LocalDate.of(2026, 11, 30))
                .currencyCode("CHF")
                .buyerReference("BUYER-REF-1")
                .orderReference("PO-2026-5501")
                .contractReference("CONTRACT-7")
                .despatchAdviceReference("DESPATCH-3")
                .seller(seller)
                .buyer(buyer)
                .paymentMeans(new PaymentMeans("58", "210000000003139471430009017", "QRR",
                        new BankAccount("CH4431999123000889012", "POFICHBEXXX", "Seller AG", "PostFinance"),
                        null))
                .paymentTerms(new PaymentTerms("Net 30", LocalDate.of(2026, 12, 31), 30,
                        new BigDecimal("2.00"), 10))
                .notes(List.of("A note"))
                .additionalReferences(List.of(new DocumentReference("PREV-1", null, "130", null)))
                .build();
    }

    private Set<String> codes(List<ConversionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ConversionDiagnostic::code).collect(Collectors.toSet());
    }

    @Test
    void swissQrTargetWarnsForEveryFieldItCannotCarry() {
        List<ConversionDiagnostic> diagnostics =
                analyzer.analyze(richInvoice(), new SwissQrBillCodec().descriptor());
        Set<String> codes = codes(diagnostics);

        // References, dates and terms the QR-bill drops silently before this change.
        assertTrue(codes.contains("LOSS_ORDER_REFERENCE"), codes::toString);
        assertTrue(codes.contains("LOSS_CONTRACT_REFERENCE"), codes::toString);
        assertTrue(codes.contains("LOSS_DESPATCH_ADVICE_REFERENCE"), codes::toString);
        assertTrue(codes.contains("LOSS_ADDITIONAL_REFERENCES"), codes::toString);
        assertTrue(codes.contains("LOSS_TAX_POINT_DATE"), codes::toString);
        assertTrue(codes.contains("LOSS_PAYMENT_TERMS"), codes::toString);
        assertTrue(codes.contains("LOSS_BANK_ACCOUNT_DETAILS"), codes::toString);

        // Party data: buyer VAT and both contacts / electronic addresses are dropped.
        assertTrue(diagnostics.stream().anyMatch(d -> "LOSS_PARTY_TAX_REGISTRATION".equals(d.code())
                && "buyer.taxRegistrations".equals(d.fieldPath())), diagnostics::toString);
        assertTrue(diagnostics.stream().anyMatch(d -> "LOSS_PARTY_CONTACT".equals(d.code())
                && "buyer.contact".equals(d.fieldPath())), diagnostics::toString);
        assertTrue(diagnostics.stream().anyMatch(d -> "LOSS_PARTY_CONTACT".equals(d.code())
                && "seller.contact".equals(d.fieldPath())), diagnostics::toString);
        assertTrue(diagnostics.stream().anyMatch(d -> "LOSS_ELECTRONIC_ADDRESS".equals(d.code())
                && "buyer.electronicAddress".equals(d.fieldPath())), diagnostics::toString);

        // Carried by the QR-bill (Swico buyer reference, seller VAT, QRR, notes): no warning.
        assertFalse(codes.contains("LOSS_BUYER_REFERENCE"), codes::toString);
        assertFalse(codes.contains("LOSS_QR_REFERENCE"), codes::toString);
        assertFalse(codes.contains("LOSS_NOTES"), codes::toString);
        assertFalse(diagnostics.stream().anyMatch(d -> "LOSS_PARTY_TAX_REGISTRATION".equals(d.code())
                && "seller.taxRegistrations".equals(d.fieldPath())), diagnostics::toString);
    }

    @Test
    void ublTargetWarnsOnlyForWhatItCannotCarry() {
        Set<String> codes = codes(analyzer.analyze(richInvoice(), new UblInvoiceCodec().descriptor()));

        // UBL carries references, tax point date, terms, contacts and VAT registrations.
        assertFalse(codes.contains("LOSS_ORDER_REFERENCE"), codes::toString);
        assertFalse(codes.contains("LOSS_CONTRACT_REFERENCE"), codes::toString);
        assertFalse(codes.contains("LOSS_DESPATCH_ADVICE_REFERENCE"), codes::toString);
        assertFalse(codes.contains("LOSS_TAX_POINT_DATE"), codes::toString);
        assertFalse(codes.contains("LOSS_PAYMENT_TERMS"), codes::toString);
        assertFalse(codes.contains("LOSS_PARTY_CONTACT"), codes::toString);
        assertFalse(codes.contains("LOSS_PARTY_TAX_REGISTRATION"), codes::toString);

        // But it does not carry structured QRR references or additional references.
        assertTrue(codes.contains("LOSS_QR_REFERENCE"), codes::toString);
        assertTrue(codes.contains("LOSS_ADDITIONAL_REFERENCES"), codes::toString);
    }

    @Test
    void ciiTargetWarnsForTaxPointDateItDoesNotWrite() {
        Set<String> codes = codes(analyzer.analyze(richInvoice(), new ZugferdCiiCodec().descriptor()));
        assertTrue(codes.contains("LOSS_TAX_POINT_DATE"), codes::toString);
        assertFalse(codes.contains("LOSS_CONTRACT_REFERENCE"), codes::toString);
    }

    @Test
    void emptyInvoiceProducesNoLossWarnings() {
        CanonicalInvoice empty = CanonicalInvoice.builder().documentNumber("INV-EMPTY").build();
        assertEquals(List.of(), analyzer.analyze(empty, new SwissQrBillCodec().descriptor()));
    }
}
