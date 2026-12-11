package io.einvoice.platform.format;

import io.einvoice.platform.model.CanonicalInvoice;
import io.einvoice.platform.model.common.LineItem;
import io.einvoice.platform.model.common.MonetaryTotals;
import io.einvoice.platform.model.common.TaxCategory;
import io.einvoice.platform.model.common.TaxSubtotal;
import io.einvoice.platform.spi.ConversionDiagnostic;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared parsing, formatting, and fallback synthesis helpers across all format codecs.
 */
public final class CodecUtils {

    public static final DateTimeFormatter BASIC_ISO_DATE = DateTimeFormatter.BASIC_ISO_DATE; // yyyyMMdd
    public static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;       // yyyy-MM-dd

    private CodecUtils() {
    }

    /**
     * Parses a decimal number accepting both European and US notations.
     *
     * <ul>
     *   <li>When both separators are present, the <em>last</em> one is the decimal separator
     *       and the other is a grouping separator: {@code 1.234,56} and {@code 1,234.56}
     *       both parse as 1234.56, {@code 1.234.567,89} as 1234567.89.</li>
     *   <li>With a single separator it is the decimal separator: {@code 1234,56} and
     *       {@code 1234.56} both parse as 1234.56.</li>
     *   <li>With several separators of the same kind, a final group of exactly 3 digits
     *       means grouping ({@code 1.234.567} is 1234567); otherwise the last separator
     *       is the decimal separator ({@code 1.234.56} is 1234.56).</li>
     *   <li>A single comma followed by exactly 3 digits is ambiguous: {@code 1,234} could be
     *       the European decimal 1.234 or US thousands 1234. This method keeps the historical
     *       behaviour of reading it as a decimal comma (1.234); callers with US-formatted
     *       data should use the unambiguous both-separators form ({@code 1,234.00}).</li>
     * </ul>
     *
     * Spaces, apostrophes (Swiss thousands separator) and underscores are stripped.
     * Returns {@code null} for null/blank input and for unparseable input.
     */
    public static BigDecimal parseDecimal(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String clean = raw.trim().replace(" ", "").replace("'", "").replace("_", "");
        String normalized = normalizeDecimalSeparators(clean);
        if (normalized == null) {
            return null;
        }
        try {
            return new BigDecimal(normalized);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String normalizeDecimalSeparators(String clean) {
        int lastDot = clean.lastIndexOf('.');
        int lastComma = clean.lastIndexOf(',');
        if (lastDot >= 0 && lastComma >= 0) {
            // Both separators present: the last one is the decimal separator.
            if (lastComma > lastDot) {
                return clean.replace(".", "").replace(',', '.');
            }
            return clean.replace(",", "");
        }
        if (lastComma >= 0) {
            if (clean.indexOf(',') == lastComma) {
                // Single comma: decimal comma (historical behaviour; see Javadoc).
                return clean.replace(',', '.');
            }
            return resolveRepeatedSeparator(clean, ',');
        }
        if (lastDot >= 0) {
            if (clean.indexOf('.') == lastDot) {
                return clean;
            }
            return resolveRepeatedSeparator(clean, '.');
        }
        return clean;
    }

    /**
     * Resolves several occurrences of the same separator: when the fragment after the last
     * occurrence has exactly 3 digits the separators are grouping separators and are removed;
     * otherwise the last occurrence is the decimal separator.
     */
    private static String resolveRepeatedSeparator(String clean, char separator) {
        int last = clean.lastIndexOf(separator);
        String tail = clean.substring(last + 1);
        if (tail.length() == 3 && tail.chars().allMatch(Character::isDigit)) {
            return clean.replace(String.valueOf(separator), "");
        }
        String withoutEarlier = clean.substring(0, last).replace(String.valueOf(separator), "");
        return withoutEarlier + "." + tail;
    }

    /**
     * Derives net payment days from issue date and due date, for formats that store a due date
     * but no explicit day count (UBL, UN/EDIFACT). Returns {@code null} when either date is
     * missing or the due date precedes the issue date.
     */
    public static Integer netDaysBetween(LocalDate issueDate, LocalDate dueDate) {
        if (issueDate == null || dueDate == null || dueDate.isBefore(issueDate)) {
            return null;
        }
        return (int) java.time.temporal.ChronoUnit.DAYS.between(issueDate, dueDate);
    }

    public static String formatAmount(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    public static String formatQuantity(BigDecimal value) {
        if (value == null) {
            return "1";
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0, RoundingMode.HALF_UP).toPlainString() : stripped.toPlainString();
    }

    public static String formatRate(BigDecimal rate) {
        if (rate == null) {
            return "0.00";
        }
        return rate.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    public static LocalDate parseFlexibleDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        if (s.length() >= 10 && s.charAt(4) == '-' && s.charAt(7) == '-') {
            try {
                return LocalDate.parse(s.substring(0, 10), ISO_DATE);
            } catch (DateTimeParseException ignored) {
            }
        }
        if (s.matches("\\d{8}")) {
            try {
                return LocalDate.parse(s, BASIC_ISO_DATE);
            } catch (DateTimeParseException ignored) {
            }
        }
        if (s.matches("\\d{6}")) {
            // YYMMDD (used in Swico S1 and EDIFACT 101)
            try {
                int yy = Integer.parseInt(s.substring(0, 2));
                int year = (yy >= 70 ? 1900 : 2000) + yy;
                int month = Integer.parseInt(s.substring(2, 4));
                int day = Integer.parseInt(s.substring(4, 6));
                return LocalDate.of(year, month, day);
            } catch (Exception ignored) {
            }
        }
        if (s.matches("\\d{2}\\.\\d{2}\\.\\d{4}")) {
            try {
                return LocalDate.parse(s, DateTimeFormatter.ofPattern("dd.MM.yyyy"));
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    public static String nonBlankOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    /**
     * Ensures a CanonicalInvoice has at least one line item when serializing to formats that strictly require lines
     * (e.g. converting from Swiss QR-bill which has no line items into UBL/ZUGFeRD/Yellowbill/IDoc/EDIFACT).
     */
    public static List<LineItem> effectiveLineItems(CanonicalInvoice invoice, List<ConversionDiagnostic> diagnostics) {
        if (!invoice.lineItems().isEmpty()) {
            return invoice.lineItems();
        }
        BigDecimal net = effectiveTaxExclusiveAmount(invoice);
        BigDecimal rate = invoice.taxSubtotals().isEmpty() ? BigDecimal.ZERO
                : nonNull(invoice.taxSubtotals().getFirst().ratePercent(), BigDecimal.ZERO);
        TaxCategory category = invoice.taxSubtotals().isEmpty() ? TaxCategory.STANDARD
                : invoice.taxSubtotals().getFirst().category();
        String description = !invoice.notes().isEmpty() ? invoice.notes().getFirst()
                : "Invoice " + nonBlankOrDefault(invoice.documentNumber(), "payment");

        diagnostics.add(ConversionDiagnostic.info("SYNTHESIZED_SUMMARY_LINE", "lineItems",
                "Source document contained no individual line items; synthesized 1 summary line item for target format compatibility."));

        return List.of(new LineItem(
                "1",
                description,
                description,
                BigDecimal.ONE,
                "C62",
                net,
                BigDecimal.ONE,
                net,
                null,
                null,
                null,
                category,
                rate,
                List.of(),
                invoice.orderReference()
        ));
    }

    /**
     * Derives coherent tax subtotals from either explicit subtotals, line items, or header totals.
     */
    public static List<TaxSubtotal> effectiveTaxSubtotals(CanonicalInvoice invoice) {
        if (!invoice.taxSubtotals().isEmpty()) {
            return invoice.taxSubtotals();
        }
        if (!invoice.lineItems().isEmpty()) {
            Map<String, TaxSubtotal> grouped = new LinkedHashMap<>();
            for (LineItem item : invoice.lineItems()) {
                TaxCategory cat = item.taxCategory() != null ? item.taxCategory() : TaxCategory.STANDARD;
                BigDecimal rate = nonNull(item.taxRatePercent(), BigDecimal.ZERO);
                String key = cat.code() + ":" + rate.stripTrailingZeros().toPlainString();
                BigDecimal lineNet = nonNull(item.lineExtensionAmount(), BigDecimal.ZERO);
                BigDecimal lineTax = lineNet.multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                grouped.merge(key, new TaxSubtotal(lineNet, lineTax, cat, rate, null),
                        (a, b) -> new TaxSubtotal(
                                a.taxableAmount().add(b.taxableAmount()),
                                a.taxAmount().add(b.taxAmount()),
                                a.category(),
                                a.ratePercent(),
                                a.exemptionReason()));
            }
            return new ArrayList<>(grouped.values());
        }
        BigDecimal net = effectiveTaxExclusiveAmount(invoice);
        BigDecimal tax = effectiveTaxTotalAmount(invoice);
        BigDecimal rate = BigDecimal.ZERO;
        if (net.compareTo(BigDecimal.ZERO) > 0 && tax.compareTo(BigDecimal.ZERO) > 0) {
            rate = tax.multiply(BigDecimal.valueOf(100)).divide(net, 2, RoundingMode.HALF_UP);
        }
        return List.of(new TaxSubtotal(net, tax, rate.compareTo(BigDecimal.ZERO) > 0 ? TaxCategory.STANDARD : TaxCategory.ZERO_RATED, rate, null));
    }

    public static BigDecimal effectiveTaxExclusiveAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.taxExclusiveAmount() != null) {
            return t.taxExclusiveAmount();
        }
        if (t != null && t.lineExtensionAmount() != null) {
            return t.lineExtensionAmount();
        }
        if (!invoice.lineItems().isEmpty()) {
            return invoice.lineItems().stream()
                    .map(LineItem::lineExtensionAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        if (t != null && t.payableAmount() != null && t.taxTotalAmount() != null) {
            return t.payableAmount().subtract(t.taxTotalAmount());
        }
        return t != null && t.payableAmount() != null ? t.payableAmount() : BigDecimal.ZERO;
    }

    public static BigDecimal effectiveTaxTotalAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.taxTotalAmount() != null) {
            return t.taxTotalAmount();
        }
        if (!invoice.taxSubtotals().isEmpty()) {
            return invoice.taxSubtotals().stream()
                    .map(TaxSubtotal::taxAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        if (t != null && t.taxInclusiveAmount() != null && t.taxExclusiveAmount() != null) {
            return t.taxInclusiveAmount().subtract(t.taxExclusiveAmount());
        }
        return BigDecimal.ZERO;
    }

    public static BigDecimal effectiveTaxInclusiveAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.taxInclusiveAmount() != null) {
            return t.taxInclusiveAmount();
        }
        if (t != null && t.payableAmount() != null) {
            return t.payableAmount();
        }
        return effectiveTaxExclusiveAmount(invoice).add(effectiveTaxTotalAmount(invoice));
    }

    public static BigDecimal effectivePayableAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.payableAmount() != null) {
            return t.payableAmount();
        }
        BigDecimal gross = effectiveTaxInclusiveAmount(invoice);
        BigDecimal prepaid = t != null && t.prepaidAmount() != null ? t.prepaidAmount() : BigDecimal.ZERO;
        return gross.subtract(prepaid);
    }

    public static BigDecimal nonNull(BigDecimal value, BigDecimal fallback) {
        return value != null ? value : fallback;
    }
}
