package io.einvoice.platform.validation.control;

import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderValidatorTest {

    private final OrderValidator validator = new OrderValidator();

    private static Party party(String name) {
        return new Party(name, null, null, null, List.of(), null, null);
    }

    private static OrderLineItem line(String id, String qty, String price, String amount) {
        return new OrderLineItem(id, "Widget", null, new BigDecimal(qty), "C62",
                new BigDecimal(price), new BigDecimal(amount), null, null, null, null);
    }

    private static CanonicalOrder order(String currency, List<OrderLineItem> lines, MonetaryTotals totals) {
        return new CanonicalOrder("PO-2026-1", LocalDate.of(2026, 12, 1), null, currency,
                null, null, party("Buyer AG"), party("Seller AG"), null, lines, totals,
                List.of(), List.of());
    }

    @Test
    void acceptsValidOrderWithZeroDiagnostics() {
        CanonicalOrder valid = order("CHF",
                List.of(line("1", "2", "100.00", "200.00")),
                new MonetaryTotals(new BigDecimal("200.00"), null, null, new BigDecimal("200.00"),
                        BigDecimal.ZERO, new BigDecimal("200.00"), null, null, new BigDecimal("200.00")));
        List<ConversionDiagnostic> diags = validator.validate(valid);
        assertTrue(diags.isEmpty(), "Expected no diagnostics, got: " + diags);
    }

    @Test
    void rejectsNonIsoCurrencyCodeAsError() {
        // ZZZ matches [A-Z]{3} but is not an ISO-4217 currency.
        List<ConversionDiagnostic> diags = validator.validate(order("ZZZ",
                List.of(line("1", "1", "10.00", "10.00")), null));
        assertTrue(diags.stream().anyMatch(d -> "INVALID_CURRENCY".equals(d.code())
                && d.severity() == DiagnosticSeverity.ERROR));
    }

    @Test
    void rejectsNegativeQuantityAndUnitPriceAsErrors() {
        List<ConversionDiagnostic> diags = validator.validate(order("CHF",
                List.of(line("1", "-2", "-100.00", "200.00")), null));
        Set<String> codes = codesOf(diags);
        assertTrue(codes.contains("NEGATIVE_LINE_QUANTITY"));
        assertTrue(codes.contains("NEGATIVE_UNIT_PRICE"));
        assertTrue(diags.stream().allMatch(d -> d.severity() == DiagnosticSeverity.ERROR));
    }

    @Test
    void rejectsEmptyLinesAsError() {
        List<ConversionDiagnostic> diags = validator.validate(order("CHF", List.of(), null));
        assertTrue(diags.stream().anyMatch(d -> "EMPTY_ORDER_LINES".equals(d.code())
                && d.severity() == DiagnosticSeverity.ERROR));
    }

    @Test
    void rejectsLineArithmeticAndPayableMismatchAsErrors() {
        List<ConversionDiagnostic> diags = validator.validate(order("CHF",
                List.of(line("1", "2", "100.00", "150.00")),
                new MonetaryTotals(new BigDecimal("999.00"), null, null, null,
                        null, new BigDecimal("200.00"), null, null, new BigDecimal("-5.00"))));
        Set<String> codes = codesOf(diags);
        assertTrue(codes.contains("LINE_AMOUNT_MISMATCH"));
        assertTrue(codes.contains("LINE_TOTAL_MISMATCH"));
        assertTrue(codes.contains("NEGATIVE_PAYABLE_AMOUNT"));
        assertTrue(codes.contains("PAYABLE_AMOUNT_MISMATCH"));
        assertTrue(diags.stream()
                .filter(d -> codes.contains(d.code()))
                .allMatch(d -> d.severity() == DiagnosticSeverity.ERROR));
    }

    private static Set<String> codesOf(List<ConversionDiagnostic> diagnostics) {
        return diagnostics.stream().map(ConversionDiagnostic::code).collect(Collectors.toSet());
    }
}
