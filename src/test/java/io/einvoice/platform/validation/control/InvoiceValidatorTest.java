package io.einvoice.platform.validation.control;

import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.BillingPeriod;
import io.einvoice.platform.documents.entity.Contact;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.documents.entity.PaymentTerms;
import io.einvoice.platform.documents.entity.PostalAddress;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxRegistration;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InvoiceValidatorTest {

    private final InvoiceValidator validator = new InvoiceValidator();

    @Test
    void acceptsValidCanonicalInvoiceWithZeroDiagnostics() {
        CanonicalInvoice valid = CanonicalInvoice.builder()
                .documentNumber("INV-2026-001")
                .typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE)
                .issueDate(LocalDate.of(2026, 11, 1))
                .dueDate(LocalDate.of(2026, 12, 1))
                .billingPeriod(new BillingPeriod(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, "S1", null,
                        List.of(TaxRegistration.vat("CHE-123.456.789 MWST")),
                        new PostalAddress("Bahnhofstrasse", "1", null, "8001", "Zurich", null, "CH"),
                        new Contact("Jane", "+41441112233", "billing@seller.ch")))
                .buyer(new Party("Buyer AG", null, "B1", null, List.of(),
                        new PostalAddress("Hauptstrasse", "5", null, "3000", "Bern", null, "CH"), null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER,
                        "210000000003139471430009017", PaymentMeans.REF_TYPE_QRR,
                        new BankAccount("CH4431999123000889012", "POFICHBEXXX", "Seller AG", null), null))
                .paymentTerms(new PaymentTerms("Net 30", LocalDate.of(2026, 12, 1), 30, new BigDecimal("2.0"), 10))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("200.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("200.00"), new BigDecimal("16.20"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("200.00"), null, null, new BigDecimal("200.00"),
                        new BigDecimal("16.20"), new BigDecimal("216.20"), null, null, new BigDecimal("216.20")))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(valid);
        assertTrue(diags.isEmpty(), "Expected no diagnostics, got: " + diags);
    }

    @Test
    void detectsDateCurrencyPartyAndContactAttributeViolations() {
        CanonicalInvoice bad = CanonicalInvoice.builder()
                .documentNumber("INV-BAD-HEADER")
                .issueDate(LocalDate.of(2026, 11, 20))
                .dueDate(LocalDate.of(2026, 11, 10))
                .billingPeriod(new BillingPeriod(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 11, 1)))
                .currencyCode("XYZ")
                .seller(new Party("Bad Seller", null, null, null,
                        List.of(TaxRegistration.vat("123")),
                        new PostalAddress("Main", null, null, "8001", null, null, "ZZ"),
                        new Contact("Bob", null, "not-an-email")))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .totals(new MonetaryTotals(BigDecimal.TEN, null, null, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, null, null, BigDecimal.TEN))
                .build();

        Set<String> codes = codesOf(validator.validate(bad));
        assertTrue(codes.contains("DUE_DATE_BEFORE_ISSUE_DATE"));
        assertTrue(codes.contains("INVALID_BILLING_PERIOD"));
        assertTrue(codes.contains("INVALID_CURRENCY"));
        assertTrue(codes.contains("INVALID_COUNTRY_CODE"));
        assertTrue(codes.contains("INCOMPLETE_ADDRESS"));
        assertTrue(codes.contains("INVALID_VAT_ID_FORMAT"));
        assertTrue(codes.contains("INVALID_EMAIL_FORMAT"));
    }

    @Test
    void detectsLineItemTaxSubtotalAllowanceAndTotalsViolations() {
        CanonicalInvoice bad = CanonicalInvoice.builder()
                .documentNumber("INV-BAD-LINES")
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .addLineItem(new LineItem("1", "", null, new BigDecimal("2"), "C62",
                        new BigDecimal("-10.00"), BigDecimal.ZERO, new BigDecimal("50.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("150.00"), List.of(), null))
                .addLineItem(new LineItem("1", "Duplicate ID Exempt", null, BigDecimal.ONE, "C62",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("80.00"),
                        null, null, null, TaxCategory.EXEMPT, new BigDecimal("8.10"), List.of(), null))
                .addAllowanceCharge(new AllowanceCharge(false, "Bad discount", null,
                        new BigDecimal("-5.00"), null, new BigDecimal("120.00"), TaxCategory.STANDARD, new BigDecimal("8.10")))
                .addTaxSubtotal(new TaxSubtotal(new BigDecimal("100.00"), new BigDecimal("25.00"),
                        TaxCategory.STANDARD, new BigDecimal("8.10"), null))
                .totals(new MonetaryTotals(new BigDecimal("130.00"), new BigDecimal("10.00"), null,
                        new BigDecimal("100.00"), new BigDecimal("25.00"), new BigDecimal("125.00"),
                        new BigDecimal("5.00"), null, new BigDecimal("-10.00")))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(bad);
        Set<String> codes = codesOf(diags);
        assertTrue(codes.contains("MISSING_LINE_NAME"));
        assertTrue(codes.contains("NEGATIVE_UNIT_PRICE"));
        assertTrue(codes.contains("INVALID_PRICE_BASE_QUANTITY"));
        assertTrue(codes.contains("INVALID_LINE_TAX_RATE"));
        assertTrue(codes.contains("DUPLICATE_LINE_ID"));
        assertTrue(codes.contains("LINE_AMOUNT_MISMATCH"));
        assertTrue(codes.contains("TAX_CATEGORY_RATE_MISMATCH"));
        assertTrue(codes.contains("INVALID_ALLOWANCE_CHARGE_AMOUNT"));
        assertTrue(codes.contains("INVALID_ALLOWANCE_CHARGE_PERCENT"));
        assertTrue(codes.contains("TAX_CALCULATION_MISMATCH"));
        assertTrue(codes.contains("TAX_EXCLUSIVE_MISMATCH"));
        assertTrue(codes.contains("PAYABLE_AMOUNT_MISMATCH"));
        assertTrue(codes.contains("NEGATIVE_PAYABLE_AMOUNT"));
        assertTrue(diags.stream().anyMatch(d -> d.severity() == DiagnosticSeverity.ERROR));
    }

    @Test
    void rejectsNegativeLineQuantityDirectly() {
        CanonicalInvoice bad = CanonicalInvoice.builder()
                .documentNumber("INV-NEG-QTY")
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .addLineItem(new LineItem("1", "Consulting", null, new BigDecimal("-2"), "HUR",
                        new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("-200.00"),
                        null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null))
                .totals(new MonetaryTotals(new BigDecimal("-200.00"), null, null, new BigDecimal("-200.00"),
                        new BigDecimal("-16.20"), new BigDecimal("-216.20"), null, null, new BigDecimal("-216.20")))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(bad);
        assertTrue(codesOf(diags).contains("NEGATIVE_LINE_QUANTITY"));
        assertTrue(diags.stream()
                .anyMatch(d -> "NEGATIVE_LINE_QUANTITY".equals(d.code())
                        && d.severity() == DiagnosticSeverity.ERROR
                        && "lineItems[0].quantity".equals(d.fieldPath())));
    }

    @Test
    void nullListsAreNormalizedAndDoNotThrowInsideValidation() {
        // The canonical model normalizes null lists to empty; validation must never
        // throw on them. A null list passed to the builder is therefore safe to validate.
        CanonicalInvoice invoice = CanonicalInvoice.builder()
                .documentNumber("INV-NULL-LISTS")
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .lineItems(null)
                .allowancesCharges(null)
                .taxSubtotals(null)
                .totals(new MonetaryTotals(BigDecimal.TEN, null, null, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, null, null, BigDecimal.TEN))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(invoice);
        Set<String> codes = codesOf(diags);
        assertTrue(codes.stream().noneMatch(c -> c.startsWith("NULL_")),
                "Normalized empty lists must not produce NULL diagnostics, got: " + diags);
    }

    @Test
    void nullElementInLineItemsFailsFastAtConstruction() {
        // List.copyOf in the CanonicalInvoice compact constructor rejects null elements,
        // so a null line item can never reach the validator: it fails fast at build time.
        // The validator's NULL_LINE_ITEM guard is defense-in-depth for future model changes.
        LineItem valid = new LineItem("1", "Consulting", null, BigDecimal.ONE, "HUR",
                new BigDecimal("100.00"), BigDecimal.ONE, new BigDecimal("100.00"),
                null, null, null, TaxCategory.STANDARD, new BigDecimal("8.10"), List.of(), null);
        // List.of rejects nulls itself, so build the list mutably to reach the builder.
        java.util.List<LineItem> items = new java.util.ArrayList<>();
        items.add(valid);
        items.add(null);
        CanonicalInvoice.Builder builder = CanonicalInvoice.builder()
                .documentNumber("INV-NULL-ELEMENT")
                .lineItems(items);
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class, builder::build);
    }

    @Test
    void detectsPaymentMeansAndPaymentTermsViolations() {
        CanonicalInvoice bad = CanonicalInvoice.builder()
                .documentNumber("INV-BAD-PAY")
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER,
                        "210000000003139471430009017", PaymentMeans.REF_TYPE_QRR,
                        // Valid standard Swiss IBAN, NOT a QR-IBAN! + invalid BIC
                        new BankAccount("CH9300762011623852957", "BADBIC", "Seller", null), null))
                .paymentTerms(new PaymentTerms("Broken terms", null, -5, new BigDecimal("150"), 10))
                .totals(new MonetaryTotals(BigDecimal.TEN, null, null, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, null, null, BigDecimal.TEN))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(bad);
        Set<String> codes = codesOf(diags);
        assertTrue(codes.contains("INVALID_BIC_FORMAT"));
        assertTrue(codes.contains("QRR_REQUIRES_QR_IBAN"));
        assertEquals(3, diags.stream().filter(d -> "INVALID_PAYMENT_TERMS".equals(d.code())).count());
    }

    @Test
    void promotedStrictnessFailuresAreErrors() {
        // Strict-by-default policy: missing invoice number, empty lines,
        // arithmetic mismatches, negative payable and invalid payment
        // identifiers are ERRORs (they block conversion), not warnings.
        CanonicalInvoice bad = CanonicalInvoice.builder()
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER,
                        "210000000003139471430009018", PaymentMeans.REF_TYPE_QRR,
                        new BankAccount("CH9300762011623852958", null, "Seller", null), null))
                .totals(new MonetaryTotals(null, null, null, null, null, null, null, null, new BigDecimal("-10.00")))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(bad);
        for (String code : List.of("MISSING_INVOICE_NUMBER", "EMPTY_INVOICE_LINES",
                "NEGATIVE_PAYABLE_AMOUNT", "INVALID_IBAN_CHECKSUM", "INVALID_QRR_CHECKSUM")) {
            assertTrue(diags.stream().anyMatch(d -> code.equals(d.code())
                            && d.severity() == DiagnosticSeverity.ERROR),
                    code + " must be an ERROR, got: " + diags);
        }
    }

    @Test
    void paymentSlipWithoutLinesButWithLineTotalIsNotEmpty() {
        // Swiss QR-bill sources carry no line items but do carry totals;
        // they must keep converting under strict validation.
        CanonicalInvoice qrLike = CanonicalInvoice.builder()
                .documentNumber("QR-1")
                .issueDate(LocalDate.of(2026, 11, 20))
                .currencyCode("CHF")
                .seller(new Party("Seller AG", null, null, null, List.of(), null, null))
                .buyer(new Party("Buyer AG", null, null, null, List.of(), null, null))
                .totals(new MonetaryTotals(new BigDecimal("100.00"), null, null, new BigDecimal("100.00"),
                        BigDecimal.ZERO, new BigDecimal("100.00"), null, null, new BigDecimal("100.00")))
                .build();

        assertTrue(codesOf(validator.validate(qrLike)).stream()
                .noneMatch("EMPTY_INVOICE_LINES"::equals));
    }

    @Test
    void paymentSlipWithoutSwicoCarriesOnlyPayableAndIsNotEmpty() {
        // Combined-address QR-bill without Swico S1: no lines, no VAT split,
        // so totals carry only tax-inclusive/payable. It must still convert
        // under strict validation (BusinessScenariosE2ETest regression).
        CanonicalInvoice qrLike = CanonicalInvoice.builder()
                .documentNumber("RF18539007547034")
                .currencyCode("CHF")
                .seller(new Party("Alpine Consulting GmbH", null, null, null, List.of(), null, null))
                .buyer(new Party("Max Mustermann", null, null, null, List.of(), null, null))
                .paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER,
                        "RF18539007547034", PaymentMeans.REF_TYPE_SCOR,
                        new BankAccount("CH9300762011623852957", null, "Alpine Consulting GmbH", null), null))
                .totals(new MonetaryTotals(null, null, null, null, null,
                        new BigDecimal("450.00"), null, null, new BigDecimal("450.00")))
                .build();

        List<ConversionDiagnostic> diags = validator.validate(qrLike);
        assertTrue(diags.stream().noneMatch(d -> d.severity() == DiagnosticSeverity.ERROR),
                "QR-derived invoice must have no ERROR diagnostics, got: " + diags);
    }

    private static Set<String> codesOf(List<ConversionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ConversionDiagnostic::code).collect(Collectors.toSet());
    }
}
