package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.PaymentTerms;
import io.einvoice.platform.documents.entity.TaxCategory;
import io.einvoice.platform.documents.entity.TaxSubtotal;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;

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

    /**
     * Warns that a numeric value was missing in the source document. The value is
     * preserved as {@code null} in the canonical model (never silently replaced
     * by 0, 0.00 or 1); downstream validation/conversion decides what to do.
     */
    public static void warnMissingNumericValue(List<ConversionDiagnostic> diagnostics,
                                               BigDecimal value, String fieldPath) {
        if (value == null) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_NUMERIC_VALUE", fieldPath,
                    fieldPath + " is missing or unparseable in the source document; "
                            + "it is preserved as null instead of being defaulted to 0."));
        }
    }

    /**
     * Warns that a numeric value needed by the target format is missing in the
     * canonical model, so serializing will have to derive it or write a default
     * (0.00 for amounts/rates, 1 for quantities). The default is never silent.
     */
    public static void warnDefaultedNumericValue(List<ConversionDiagnostic> diagnostics,
                                                 BigDecimal value, String fieldPath, String defaultedTo) {
        if (value == null) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", fieldPath,
                    fieldPath + " is missing; the target format requires a value, so it will be "
                            + defaultedTo + " instead of being carried over from the source."));
        }
    }

    /**
     * Warns that an identity value (document number, currency, party id, line
     * name, ...) was missing and an invented default is being written instead,
     * so a placeholder such as INV-UNKNOWN, CHF/EUR, SENDER or "Item" is never
     * silent. {@code defaultedTo} describes the invented value, e.g.
     * {@code "\"INV-UNKNOWN\""} or {@code "today's date"}.
     */
    public static void warnDefaultedIdentity(List<ConversionDiagnostic> diagnostics,
                                             String value, String fieldPath, String defaultedTo) {
        if (value == null || value.isBlank()) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", fieldPath,
                    fieldPath + " is missing; the target format requires a value, so it will be "
                            + "defaulted to " + defaultedTo
                            + " instead of being carried over from the source."));
        }
    }

    /**
     * Parses a document type code (UNTDID 1001 or a known alias such as CRME,
     * INVO, INVOICE or CREDITNOTE) without silently collapsing unknown codes
     * to a commercial invoice: a blank code warns MISSING_VALUE_DEFAULTED and
     * an unrecognized non-blank code warns LOSS_TYPE_CODE; both fall back to
     * {@link InvoiceTypeCode#COMMERCIAL_INVOICE} (380), as before.
     */
    public static InvoiceTypeCode parseTypeCode(String raw, List<ConversionDiagnostic> diagnostics) {
        if (raw == null || raw.isBlank()) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", "typeCode",
                    "typeCode is missing in the source document; it will be defaulted to "
                            + "380 (commercial invoice) instead of being carried over from the source."));
            return InvoiceTypeCode.COMMERCIAL_INVOICE;
        }
        String normalized = raw.trim().toUpperCase();
        for (InvoiceTypeCode value : InvoiceTypeCode.values()) {
            if (value.unCode().equals(normalized)) {
                return value;
            }
        }
        return switch (normalized) {
            case "CRME", "CREDIT", "CREDITNOTE", "CREDIT_NOTE", "GUTSCHRIFT" -> InvoiceTypeCode.CREDIT_NOTE;
            case "DEBIT", "DEBITNOTE", "DEBIT_NOTE" -> InvoiceTypeCode.DEBIT_NOTE;
            case "INVO", "INVOICE" -> InvoiceTypeCode.COMMERCIAL_INVOICE;
            default -> {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_TYPE_CODE", "typeCode",
                        "Document type code '" + raw.trim() + "' is not a recognized invoice type code; "
                                + "it is collapsed to 380 (commercial invoice) and the original type is lost."));
                yield InvoiceTypeCode.COMMERCIAL_INVOICE;
            }
        };
    }

    /**
     * Parses a tax category code (UNCL5305) without silently collapsing
     * unknown codes to standard-rated: a blank code warns
     * MISSING_VALUE_DEFAULTED and an unrecognized non-blank code warns
     * LOSS_TAX_CATEGORY; both fall back to {@link TaxCategory#STANDARD} (S),
     * as before.
     */
    public static TaxCategory parseTaxCategory(String raw, List<ConversionDiagnostic> diagnostics,
                                               String fieldPath) {
        if (raw == null || raw.isBlank()) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", fieldPath,
                    fieldPath + " is missing in the source document; it will be defaulted to "
                            + "S (standard-rated) instead of being carried over from the source."));
            return TaxCategory.STANDARD;
        }
        String normalized = raw.trim().toUpperCase();
        for (TaxCategory category : TaxCategory.values()) {
            if (category.code().equals(normalized) || category.name().equals(normalized)) {
                return category;
            }
        }
        diagnostics.add(ConversionDiagnostic.warning("LOSS_TAX_CATEGORY", fieldPath,
                "Tax category code '" + raw.trim() + "' at " + fieldPath + " is not a recognized "
                        + "UNCL5305 category; it is collapsed to S (standard-rated) and the original "
                        + "category is lost."));
        return TaxCategory.STANDARD;
    }

    /**
     * Category code of a tax subtotal for serialization, defaulting a missing
     * (null) category to S with a MISSING_VALUE_DEFAULTED warning instead of
     * throwing a NullPointerException.
     */
    public static String taxCategoryCodeOrDefault(TaxSubtotal subtotal,
                                                  List<ConversionDiagnostic> diagnostics, int index) {
        if (subtotal.category() == null) {
            String fieldPath = "taxSubtotals[" + index + "].category";
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", fieldPath,
                    fieldPath + " is missing; the target format requires a tax category, so it will be "
                            + "defaulted to S (standard-rated) instead of being carried over from the source."));
            return TaxCategory.STANDARD.code();
        }
        return subtotal.category().code();
    }

    /**
     * Warns when the invoice type cannot be expressed by a target format that
     * only distinguishes commercial invoice from credit note (Yellowbill 2,
     * SAP IDoc BSART, Swiss QR-bill payment request), so e.g. a debit note
     * (383) does not silently become a plain invoice.
     */
    public static void warnIfTypeCodeCollapsed(CanonicalInvoice invoice,
                                               List<ConversionDiagnostic> diagnostics, String targetFormat) {
        InvoiceTypeCode type = invoice.typeCode();
        if (type != InvoiceTypeCode.COMMERCIAL_INVOICE && type != InvoiceTypeCode.CREDIT_NOTE) {
            diagnostics.add(ConversionDiagnostic.warning("LOSS_TYPE_CODE", "typeCode",
                    "Document type " + type.unCode() + " (" + type.description() + ") cannot be expressed in "
                            + targetFormat + ", which only distinguishes a commercial invoice from a credit "
                            + "note; it will be written as a plain invoice/payment request and the original "
                            + "type is lost."));
        }
    }

    /**
     * Warns per tax subtotal / line item when the tax category cannot survive
     * a target format that carries no category and re-derives it from the tax
     * rate (Yellowbill 2, SAP IDoc): only S and Z survive (0% rate becomes Z,
     * anything else S), so E/AE/K/G/O collapse silently without this warning.
     */
    public static void warnIfTaxCategoryCollapsed(CanonicalInvoice invoice,
                                                  List<ConversionDiagnostic> diagnostics, String targetFormat) {
        for (int i = 0; i < invoice.taxSubtotals().size(); i++) {
            warnIfCategoryCollapsed(invoice.taxSubtotals().get(i).category(),
                    "taxSubtotals[" + i + "].category", diagnostics, targetFormat);
        }
        for (int i = 0; i < invoice.lineItems().size(); i++) {
            warnIfCategoryCollapsed(invoice.lineItems().get(i).taxCategory(),
                    "lineItems[" + i + "].taxCategory", diagnostics, targetFormat);
        }
    }

    private static void warnIfCategoryCollapsed(TaxCategory category, String fieldPath,
                                                List<ConversionDiagnostic> diagnostics, String targetFormat) {
        if (category != null && category != TaxCategory.STANDARD && category != TaxCategory.ZERO_RATED) {
            diagnostics.add(ConversionDiagnostic.warning("LOSS_TAX_CATEGORY", fieldPath,
                    "Tax category " + category.code() + " at " + fieldPath + " does not survive "
                            + targetFormat + ", which carries no tax category and re-derives it from the "
                            + "tax rate (0% becomes Z, otherwise S); the original category is lost."));
        }
    }

    /**
     * Parse-side audit: warns (MISSING_NUMERIC_VALUE) for every important numeric
     * field that is absent in the canonical invoice, so a missing price, quantity,
     * amount or tax rate is visible in diagnostics instead of later surfacing as
     * an invented 0.00. Actual zero values in the source do not warn. Also warns
     * (MISSING_VALUE_DEFAULTED) when identity values (document number, issue
     * date, currency) are absent, because serializing will have to invent them.
     * A currency the parser already defaulted is warned about at the parse site
     * instead, where the raw value is still visible.
     */
    public static void warnOnMissingParsedValues(CanonicalInvoice invoice,
                                                 List<ConversionDiagnostic> diagnostics) {
        auditMissingValues(invoice, diagnostics, false, null);
    }

    /**
     * Serialize-side audit: warns (MISSING_VALUE_DEFAULTED) for every important
     * numeric field that is absent in the canonical invoice and will therefore be
     * derived or defaulted (0.00 / quantity 1) by the target format writer.
     * Actual zero values do not warn. Also warns for invented identity defaults
     * (document number, issue date, line id/name), but not for the currency:
     * use the overload with the codec's currency default for that.
     */
    public static void warnOnMissingValuesToSerialize(CanonicalInvoice invoice,
                                                      List<ConversionDiagnostic> diagnostics) {
        warnOnMissingValuesToSerialize(invoice, diagnostics, null);
    }

    /**
     * As {@link #warnOnMissingValuesToSerialize(CanonicalInvoice, List)}, plus a
     * MISSING_VALUE_DEFAULTED warning when the currency is missing and the codec
     * will invent {@code currencyDefault} (e.g. CHF or EUR). A null
     * {@code currencyDefault} disables the currency warning.
     */
    public static void warnOnMissingValuesToSerialize(CanonicalInvoice invoice,
                                                      List<ConversionDiagnostic> diagnostics,
                                                      String currencyDefault) {
        auditMissingValues(invoice, diagnostics, true, currencyDefault);
    }

    private static void auditMissingValues(CanonicalInvoice invoice,
                                           List<ConversionDiagnostic> diagnostics, boolean serializing,
                                           String currencyDefault) {
        auditIdentityValues(invoice, diagnostics, serializing, currencyDefault);
        for (int i = 0; i < invoice.lineItems().size(); i++) {
            LineItem item = invoice.lineItems().get(i);
            String path = "lineItems[" + i + "]";
            auditField(diagnostics, item.quantity(), path + ".quantity", serializing, "defaulted to quantity 1");
            auditField(diagnostics, item.unitPrice(), path + ".unitPrice", serializing,
                    "derived from the line amount or defaulted to 0.00");
            auditField(diagnostics, item.lineExtensionAmount(), path + ".lineExtensionAmount", serializing,
                    "derived from quantity * unit price or defaulted to 0.00");
            auditField(diagnostics, item.taxRatePercent(), path + ".taxRatePercent", serializing,
                    "defaulted to a 0.00 tax rate or omitted");
            for (int j = 0; j < item.allowancesCharges().size(); j++) {
                auditField(diagnostics, item.allowancesCharges().get(j).amount(),
                        path + ".allowancesCharges[" + j + "].amount", serializing, "defaulted to 0.00");
            }
        }
        for (int i = 0; i < invoice.allowancesCharges().size(); i++) {
            var ac = invoice.allowancesCharges().get(i);
            String path = "allowancesCharges[" + i + "]";
            auditField(diagnostics, ac.amount(), path + ".amount", serializing, "defaulted to 0.00 or omitted");
            if (ac.taxCategory() != null) {
                auditField(diagnostics, ac.taxRatePercent(), path + ".taxRatePercent", serializing,
                        "defaulted to a 0.00 tax rate or omitted");
            }
        }
        for (int i = 0; i < invoice.taxSubtotals().size(); i++) {
            TaxSubtotal ts = invoice.taxSubtotals().get(i);
            String path = "taxSubtotals[" + i + "]";
            auditField(diagnostics, ts.taxableAmount(), path + ".taxableAmount", serializing, "defaulted to 0.00");
            auditField(diagnostics, ts.taxAmount(), path + ".taxAmount", serializing, "defaulted to 0.00");
            auditField(diagnostics, ts.ratePercent(), path + ".ratePercent", serializing,
                    "defaulted to a 0.00 tax rate or omitted");
        }
        if (!serializing) {
            if (invoice.totals() == null || invoice.totals().payableAmount() == null) {
                warnMissingNumericValue(diagnostics, null, "totals.payableAmount");
            }
        } else if (!payableAmountIsDerivable(invoice)) {
            warnDefaultedNumericValue(diagnostics, null, "totals.payableAmount", "defaulted to 0.00");
        }
    }

    /**
     * Identity counterpart of the numeric audit: document number, issue date,
     * currency and line id/name are invented by the writers when missing
     * (INV-UNKNOWN, today's date, a codec-specific currency, a generated line
     * id, "Item"), so their absence must warn instead of passing silently.
     * On the parse side the values stay null in the canonical model and the
     * warning says they will be defaulted when serializing; a currency the
     * parser already defaulted is warned about at the parse site, so here it
     * only warns when it is still null (no CUX/header seen) or, on serialize,
     * when the codec passes its currency default.
     */
    private static void auditIdentityValues(CanonicalInvoice invoice,
                                            List<ConversionDiagnostic> diagnostics, boolean serializing,
                                            String currencyDefault) {
        warnDefaultedIdentity(diagnostics, invoice.documentNumber(), "documentNumber", "\"INV-UNKNOWN\"");
        warnDefaultedIdentity(diagnostics,
                invoice.issueDate() != null ? invoice.issueDate().toString() : null,
                "issueDate", "today's date");
        if (!serializing) {
            warnDefaultedIdentity(diagnostics, invoice.currencyCode(), "currencyCode",
                    "the target format's default currency");
        } else if (currencyDefault != null) {
            warnDefaultedIdentity(diagnostics, invoice.currencyCode(), "currencyCode",
                    "\"" + currencyDefault + "\"");
        }
        if (serializing) {
            for (int i = 0; i < invoice.lineItems().size(); i++) {
                LineItem item = invoice.lineItems().get(i);
                warnDefaultedIdentity(diagnostics, item.id(),
                        "lineItems[" + i + "].id", "a generated sequential line id");
                warnDefaultedIdentity(diagnostics, item.name(),
                        "lineItems[" + i + "].name", "\"Item\"");
            }
        }
    }

    private static void auditField(List<ConversionDiagnostic> diagnostics, BigDecimal value,
                                   String fieldPath, boolean serializing, String defaultedTo) {
        if (value != null) {
            return;
        }
        if (serializing) {
            warnDefaultedNumericValue(diagnostics, null, fieldPath, defaultedTo);
        } else {
            warnMissingNumericValue(diagnostics, null, fieldPath);
        }
    }

    /**
     * Warns when line-level allowances/charges cannot be expressed by a target
     * format, so they are not dropped silently. Document-level allowances are
     * covered by CapabilityLossAnalyzer / the ALLOWANCES_CHARGES capability.
     */
    public static void warnIfLineAllowancesUnsupported(CanonicalInvoice invoice,
                                                       List<ConversionDiagnostic> diagnostics,
                                                       String targetFormat) {
        for (int i = 0; i < invoice.lineItems().size(); i++) {
            if (!invoice.lineItems().get(i).allowancesCharges().isEmpty()) {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_LINE_ALLOWANCES_CHARGES",
                        "lineItems[" + i + "].allowancesCharges",
                        "Line-level allowances/charges on lineItems[" + i + "] cannot be expressed in "
                                + targetFormat + " and will not be written."));
            }
        }
    }

    /**
     * Warns when a cash discount cannot be expressed by a target format, so it
     * is not dropped silently. Formats that carry discount percent/days
     * (UBL, SAP IDoc, Swiss QR-bill via Swico S1 field 40) do not call this.
     */
    public static void warnIfPaymentTermsDiscountUnsupported(CanonicalInvoice invoice,
                                                             List<ConversionDiagnostic> diagnostics,
                                                             String targetFormat) {
        PaymentTerms terms = invoice.paymentTerms();
        if (terms == null) {
            return;
        }
        if (terms.discountPercent() != null) {
            diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DISCOUNT",
                    "paymentTerms.discountPercent",
                    targetFormat + " payment terms do not carry a cash-discount percentage; "
                            + terms.discountPercent() + "% discount will be omitted."));
        }
        if (terms.discountDays() != null) {
            diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DISCOUNT",
                    "paymentTerms.discountDays",
                    targetFormat + " payment terms do not carry a cash-discount period; "
                            + terms.discountDays() + " discount day(s) will be omitted."));
        }
    }

    /**
     * Effective due date for serialization: header due date wins, then the
     * payment-terms due date, then issue date + net days when only the day
     * count is known (it round-trips back into netDays on parse).
     */
    public static LocalDate effectiveDueDate(CanonicalInvoice invoice, LocalDate issueDate) {
        if (invoice.dueDate() != null) {
            return invoice.dueDate();
        }
        PaymentTerms terms = invoice.paymentTerms();
        if (terms == null) {
            return null;
        }
        if (terms.dueDate() != null) {
            return terms.dueDate();
        }
        if (terms.netDays() != null && issueDate != null) {
            return issueDate.plusDays(terms.netDays());
        }
        return null;
    }

    private static boolean payableAmountIsDerivable(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && (t.payableAmount() != null || t.taxInclusiveAmount() != null
                || t.taxExclusiveAmount() != null || t.lineExtensionAmount() != null)) {
            return true;
        }
        return invoice.lineItems().stream().anyMatch(item -> item.lineExtensionAmount() != null);
    }

    /**
     * Formats an amount with two decimals. NOTE: {@code null} becomes "0.00" —
     * callers serializing a possibly-missing amount must warn first via
     * {@link #warnOnMissingValuesToSerialize} so the default is never silent.
     */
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
        if (invoice.taxSubtotals().isEmpty() || invoice.taxSubtotals().getFirst().ratePercent() == null) {
            warnDefaultedNumericValue(diagnostics, null, "lineItems[0].taxRatePercent",
                    "defaulted to a 0.00 tax rate on the synthesized summary line");
        }
        if (payableIsOnlyKnownAmount(invoice)) {
            diagnostics.add(ConversionDiagnostic.warning("PAYABLE_AMOUNT_TREATED_AS_NET", "totals.payableAmount",
                    "Only the payable (gross) amount is known; no tax total or tax-exclusive amount is "
                            + "available, so the payable amount is written as the net amount of the "
                            + "synthesized summary line at a 0% tax rate. The tax contained in the "
                            + "payable amount, if any, is lost."));
        }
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
        return effectiveTaxSubtotals(invoice, null);
    }

    /**
     * As {@link #effectiveTaxSubtotals(CanonicalInvoice)}, but warns into
     * {@code diagnostics} (when non-null) whenever a missing tax rate or line
     * amount has to be defaulted to zero to synthesize a subtotal.
     */
    public static List<TaxSubtotal> effectiveTaxSubtotals(CanonicalInvoice invoice,
                                                          List<ConversionDiagnostic> diagnostics) {
        if (!invoice.taxSubtotals().isEmpty()) {
            return invoice.taxSubtotals();
        }
        if (!invoice.lineItems().isEmpty()) {
            Map<String, TaxSubtotal> grouped = new LinkedHashMap<>();
            for (int i = 0; i < invoice.lineItems().size(); i++) {
                LineItem item = invoice.lineItems().get(i);
                TaxCategory cat = item.taxCategory() != null ? item.taxCategory() : TaxCategory.STANDARD;
                if (diagnostics != null && item.taxRatePercent() == null) {
                    warnDefaultedNumericValue(diagnostics, null, "taxSubtotals.ratePercent",
                            "defaulted to a 0.00 tax rate (lineItems[" + i + "].taxRatePercent is missing)");
                }
                if (diagnostics != null && item.lineExtensionAmount() == null) {
                    warnDefaultedNumericValue(diagnostics, null, "taxSubtotals.taxableAmount",
                            "defaulted to 0.00 (lineItems[" + i + "].lineExtensionAmount is missing)");
                }
                BigDecimal rate = nonNull(item.taxRatePercent(), BigDecimal.ZERO);
                String key = subtotalKey(cat, rate);
                BigDecimal lineNet = nonNull(item.lineExtensionAmount(), BigDecimal.ZERO);
                grouped.merge(key, new TaxSubtotal(lineNet, BigDecimal.ZERO, cat, rate, null),
                        (a, b) -> new TaxSubtotal(
                                a.taxableAmount().add(b.taxableAmount()),
                                BigDecimal.ZERO,
                                a.category(),
                                a.ratePercent(),
                                a.exemptionReason()));
            }
            applyDocumentAllowancesCharges(invoice, grouped, diagnostics);
            // Tax is computed on the allowance/charge-adjusted taxable amount
            // (EN 16931 BT-116/BT-117), not on the raw line sum.
            List<TaxSubtotal> result = new ArrayList<>();
            for (TaxSubtotal ts : grouped.values()) {
                BigDecimal tax = ts.taxableAmount().multiply(nonNull(ts.ratePercent(), BigDecimal.ZERO))
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                result.add(new TaxSubtotal(ts.taxableAmount(), tax, ts.category(), ts.ratePercent(),
                        ts.exemptionReason()));
            }
            return result;
        }
        BigDecimal net = effectiveTaxExclusiveAmount(invoice);
        BigDecimal tax = effectiveTaxTotalAmount(invoice);
        if (diagnostics != null && payableIsOnlyKnownAmount(invoice)) {
            diagnostics.add(ConversionDiagnostic.warning("PAYABLE_AMOUNT_TREATED_AS_NET", "totals.payableAmount",
                    "Only the payable (gross) amount is known; no tax total or tax-exclusive amount is "
                            + "available, so the synthesized tax subtotal treats the payable amount as "
                            + "the taxable amount at a 0% tax rate. The tax contained in the payable "
                            + "amount, if any, is lost."));
        }
        if (diagnostics != null && (invoice.totals() == null || invoice.totals().taxTotalAmount() == null)
                && net.compareTo(BigDecimal.ZERO) != 0) {
            warnDefaultedNumericValue(diagnostics, null, "totals.taxTotalAmount",
                    "defaulted to 0.00 tax on the synthesized tax subtotal");
        }
        BigDecimal rate = BigDecimal.ZERO;
        if (net.compareTo(BigDecimal.ZERO) > 0 && tax.compareTo(BigDecimal.ZERO) > 0) {
            rate = tax.multiply(BigDecimal.valueOf(100)).divide(net, 2, RoundingMode.HALF_UP);
        }
        return List.of(new TaxSubtotal(net, tax, rate.compareTo(BigDecimal.ZERO) > 0 ? TaxCategory.STANDARD : TaxCategory.ZERO_RATED, rate, null));
    }

    /**
     * Document-level allowance total (EN 16931 BT-107): the declared total when
     * present, otherwise the sum of the document allowance detail, otherwise
     * {@code null} so callers can omit the element entirely.
     */
    public static BigDecimal effectiveAllowanceTotalAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.allowanceTotalAmount() != null) {
            return t.allowanceTotalAmount();
        }
        return sumDocumentAllowancesCharges(invoice, false);
    }

    /**
     * Document-level charge total (EN 16931 BT-108): the declared total when
     * present, otherwise the sum of the document charge detail, otherwise
     * {@code null} so callers can omit the element entirely.
     */
    public static BigDecimal effectiveChargeTotalAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.chargeTotalAmount() != null) {
            return t.chargeTotalAmount();
        }
        return sumDocumentAllowancesCharges(invoice, true);
    }

    private static BigDecimal sumDocumentAllowancesCharges(CanonicalInvoice invoice, boolean charge) {
        BigDecimal sum = null;
        for (AllowanceCharge ac : invoice.allowancesCharges()) {
            if (ac.chargeIndicator() == charge && ac.amount() != null) {
                sum = sum == null ? ac.amount() : sum.add(ac.amount());
            }
        }
        return sum;
    }

    private static BigDecimal allowanceTotalOrZero(CanonicalInvoice invoice) {
        return nonNull(effectiveAllowanceTotalAmount(invoice), BigDecimal.ZERO);
    }

    private static BigDecimal chargeTotalOrZero(CanonicalInvoice invoice) {
        return nonNull(effectiveChargeTotalAmount(invoice), BigDecimal.ZERO);
    }

    private static BigDecimal prepaidOrZero(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        return t != null && t.prepaidAmount() != null ? t.prepaidAmount() : BigDecimal.ZERO;
    }

    private static BigDecimal roundingOrZero(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        return t != null && t.roundingAmount() != null ? t.roundingAmount() : BigDecimal.ZERO;
    }

    /**
     * True when the payable (gross) amount is the only monetary amount known:
     * deriving a net amount from it necessarily treats gross as net at 0% tax,
     * which callers with diagnostics must warn about
     * (PAYABLE_AMOUNT_TREATED_AS_NET) instead of doing silently.
     */
    private static boolean payableIsOnlyKnownAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        return t != null && t.payableAmount() != null
                && t.taxExclusiveAmount() == null && t.lineExtensionAmount() == null
                && t.taxInclusiveAmount() == null && t.taxTotalAmount() == null
                && invoice.lineItems().isEmpty() && invoice.taxSubtotals().isEmpty();
    }

    private static String subtotalKey(TaxCategory category, BigDecimal rate) {
        return category.code() + ":" + rate.stripTrailingZeros().toPlainString();
    }

    /**
     * Applies document-level allowances/charges to the synthesized tax
     * subtotals: each allowance reduces, each charge increases, the taxable
     * amount of its tax category/rate group (EN 16931 BT-116). An allowance or
     * charge whose category/rate does not identify exactly one group is
     * applied to the single group when there is only one; otherwise it is
     * left unallocated and warned about instead of silently overstating the
     * taxable amount.
     */
    private static void applyDocumentAllowancesCharges(CanonicalInvoice invoice,
                                                       Map<String, TaxSubtotal> grouped,
                                                       List<ConversionDiagnostic> diagnostics) {
        for (int i = 0; i < invoice.allowancesCharges().size(); i++) {
            AllowanceCharge ac = invoice.allowancesCharges().get(i);
            String path = "allowancesCharges[" + i + "]";
            if (ac.amount() == null) {
                if (diagnostics != null) {
                    warnDefaultedNumericValue(diagnostics, null, path + ".amount",
                            "defaulted to 0.00 in the synthesized tax subtotals");
                }
                continue;
            }
            BigDecimal signed = ac.chargeIndicator() ? ac.amount() : ac.amount().negate();
            String key = null;
            if (ac.taxCategory() != null && ac.taxRatePercent() != null) {
                key = subtotalKey(ac.taxCategory(), ac.taxRatePercent());
            } else if (ac.taxCategory() != null) {
                List<String> matching = grouped.keySet().stream()
                        .filter(k -> k.startsWith(ac.taxCategory().code() + ":"))
                        .toList();
                if (matching.size() == 1) {
                    key = matching.getFirst();
                }
            } else if (grouped.size() == 1) {
                key = grouped.keySet().iterator().next();
            }
            if (key == null) {
                if (diagnostics != null) {
                    diagnostics.add(ConversionDiagnostic.warning("TAX_SUBTOTAL_ALLOWANCE_UNALLOCATED", path,
                            "Document-level " + (ac.chargeIndicator() ? "charge" : "allowance") + " of "
                                    + ac.amount() + " has no tax category/rate identifying a single tax "
                                    + "subtotal group, so it could not be allocated in the synthesized tax "
                                    + "breakdown; the taxable amounts may be overstated."));
                }
                continue;
            }
            TaxSubtotal existing = grouped.get(key);
            if (existing == null) {
                grouped.put(key, new TaxSubtotal(signed, BigDecimal.ZERO, ac.taxCategory(),
                        ac.taxRatePercent(), null));
            } else {
                grouped.put(key, new TaxSubtotal(existing.taxableAmount().add(signed), BigDecimal.ZERO,
                        existing.category(), existing.ratePercent(), existing.exemptionReason()));
            }
        }
    }

    /**
     * Line extension total (EN 16931 BT-106): declared total, else sum of line
     * net amounts, else tax-exclusive amount with document allowances added
     * back and charges removed (BT-109 = BT-106 - BT-107 + BT-108).
     */
    public static BigDecimal effectiveLineExtensionAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.lineExtensionAmount() != null) {
            return t.lineExtensionAmount();
        }
        if (!invoice.lineItems().isEmpty()) {
            return invoice.lineItems().stream()
                    .map(LineItem::lineExtensionAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        return effectiveTaxExclusiveAmount(invoice)
                .add(allowanceTotalOrZero(invoice))
                .subtract(chargeTotalOrZero(invoice));
    }

    /**
     * Tax-exclusive total (EN 16931 BT-109): declared total, else line
     * extension total minus document allowances plus document charges, else
     * derived backwards from tax-inclusive/payable amounts (accounting for
     * prepaid and rounding amounts). When only the payable amount is known it
     * is returned as-is; that gross-as-net fallback is warned about by the
     * diagnostics-aware callers (see PAYABLE_AMOUNT_TREATED_AS_NET).
     */
    public static BigDecimal effectiveTaxExclusiveAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.taxExclusiveAmount() != null) {
            return t.taxExclusiveAmount();
        }
        if ((t != null && t.lineExtensionAmount() != null) || !invoice.lineItems().isEmpty()) {
            BigDecimal lineTotal = t != null && t.lineExtensionAmount() != null
                    ? t.lineExtensionAmount()
                    : invoice.lineItems().stream()
                            .map(LineItem::lineExtensionAmount)
                            .filter(v -> v != null)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            return lineTotal.subtract(allowanceTotalOrZero(invoice)).add(chargeTotalOrZero(invoice));
        }
        if (t != null && t.taxInclusiveAmount() != null) {
            return t.taxInclusiveAmount().subtract(effectiveTaxTotalAmount(invoice));
        }
        if (t != null && t.payableAmount() != null) {
            return t.payableAmount().add(prepaidOrZero(invoice)).subtract(roundingOrZero(invoice))
                    .subtract(effectiveTaxTotalAmount(invoice));
        }
        return BigDecimal.ZERO;
    }

    /**
     * Tax total (EN 16931 BT-110): when a tax breakdown is present its sum is
     * authoritative (BR-CO-14), so the header total can never disagree with
     * the breakdown written alongside it. Otherwise the declared total, else
     * tax-inclusive minus tax-exclusive, else the tax synthesized from line
     * items and document allowances/charges.
     */
    public static BigDecimal effectiveTaxTotalAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (!invoice.taxSubtotals().isEmpty()
                && invoice.taxSubtotals().stream().anyMatch(ts -> ts.taxAmount() != null)) {
            return invoice.taxSubtotals().stream()
                    .map(TaxSubtotal::taxAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        if (t != null && t.taxTotalAmount() != null) {
            return t.taxTotalAmount();
        }
        if (t != null && t.taxInclusiveAmount() != null && t.taxExclusiveAmount() != null) {
            return t.taxInclusiveAmount().subtract(t.taxExclusiveAmount());
        }
        if (!invoice.lineItems().isEmpty()) {
            return effectiveTaxSubtotals(invoice).stream()
                    .map(TaxSubtotal::taxAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        return BigDecimal.ZERO;
    }

    /**
     * Tax-inclusive total (EN 16931 BT-112): declared total, else payable
     * amount with prepaid removed and rounding reversed
     * (BT-115 = BT-112 - BT-113 + BT-114), else tax-exclusive plus tax total.
     */
    public static BigDecimal effectiveTaxInclusiveAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.taxInclusiveAmount() != null) {
            return t.taxInclusiveAmount();
        }
        if (t != null && t.payableAmount() != null) {
            return t.payableAmount().add(prepaidOrZero(invoice)).subtract(roundingOrZero(invoice));
        }
        return effectiveTaxExclusiveAmount(invoice).add(effectiveTaxTotalAmount(invoice));
    }

    /**
     * Payable amount (EN 16931 BT-115): declared total, else tax-inclusive
     * amount minus prepaid amount plus rounding amount.
     */
    public static BigDecimal effectivePayableAmount(CanonicalInvoice invoice) {
        MonetaryTotals t = invoice.totals();
        if (t != null && t.payableAmount() != null) {
            return t.payableAmount();
        }
        return effectiveTaxInclusiveAmount(invoice)
                .subtract(prepaidOrZero(invoice))
                .add(roundingOrZero(invoice));
    }

    public static BigDecimal nonNull(BigDecimal value, BigDecimal fallback) {
        return value != null ? value : fallback;
    }
}
