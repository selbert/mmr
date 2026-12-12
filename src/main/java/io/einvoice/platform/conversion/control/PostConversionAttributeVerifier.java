package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.documents.entity.PaymentTerms;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.conversion.entity.DiagnosticSeverity;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.conversion.entity.ParseResult;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.function.Function;

/**
 * Post-conversion verification: re-parses the serialized target output and checks that core
 * business attributes survived, according to the target format's capabilities.
 *
 * <p>{@code verified=true} requires the output to actually re-parse into a document of the
 * same type with every checked attribute matching, no ERROR diagnostics on re-parse, and no
 * {@code LOSS_*} warnings anywhere in the conversion: a lossy conversion is never reported
 * as fully verified, it is {@code verified=false} with a
 * {@code POST_CONVERSION_LOSSY_CONVERSION} diagnostic naming the loss codes. The same holds
 * for best-effort conversions that proceeded despite ERROR diagnostics
 * ({@code POST_CONVERSION_ERROR_DIAGNOSTICS}) and for conversions that invented default
 * values for missing fields, announced as {@code MISSING_VALUE_DEFAULTED} during parsing,
 * serialization or re-parsing ({@code POST_CONVERSION_DEFAULTED_VALUES}): output built on
 * invalid or invented data is never claimed as fully verified, even where the checked
 * attributes happen to match. Output that re-parses to nothing, or to the wrong document
 * type, is reported as not verified instead of silently passing because there was nothing
 * to compare (previously the case for orders and null documents).</p>
 *
 * <p>Checked attributes include the payment fields (IBAN, payment reference and its type,
 * payment-means code) and dates/payment terms (issue date, due date, terms due date, net
 * days, discount percent/days) whenever the source carries them and the target format
 * declares the corresponding capability ({@code BANK_ACCOUNT}/{@code QR_REFERENCE},
 * {@code PAYMENT_TERMS}). Free-text payment-terms description is not compared: several
 * formats legitimately rewrite it (e.g. Swiss QR-bill Swico terms).</p>
 */
@ApplicationScoped
public class PostConversionAttributeVerifier {

    private static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.01");
    private static final BigDecimal QUANTITY_TOLERANCE = new BigDecimal("0.001");

    public record VerificationOutcome(boolean verified, List<ConversionDiagnostic> diagnostics) {
        public VerificationOutcome {
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        }
    }

    public VerificationOutcome verify(BusinessDocument source, byte[] serializedBytes, FormatCodec targetCodec) {
        return verify(source, serializedBytes, targetCodec, List.of());
    }

    /**
     * @param conversionDiagnostics diagnostics already emitted by parsing, validation, loss
     *                              analysis and serialization; any ERROR diagnostic,
     *                              {@code LOSS_*} warning or {@code MISSING_VALUE_DEFAULTED}
     *                              warning among them makes the outcome not verified (partial
     *                              fidelity, explicitly reported instead of claimed as full
     *                              verification)
     */
    public VerificationOutcome verify(BusinessDocument source, byte[] serializedBytes, FormatCodec targetCodec,
                                      List<ConversionDiagnostic> conversionDiagnostics) {
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        if (source == null) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_NO_SOURCE", "$",
                    "No source document was available for post-conversion verification."));
            return new VerificationOutcome(false, diagnostics);
        }
        ParseResult<? extends BusinessDocument> reparsed;
        try {
            reparsed = targetCodec.parse(serializedBytes, source.documentType());
        } catch (Exception e) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_REPARSE_FAILED", "$",
                    "Target output could not be re-parsed for attribute verification."));
            return new VerificationOutcome(false, diagnostics);
        }
        BusinessDocument output = reparsed != null ? reparsed.document() : null;
        if (output == null) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_EMPTY_OUTPUT", "$",
                    "Target output re-parsed to no document, so attribute preservation cannot be verified."));
            return new VerificationOutcome(false, diagnostics);
        }
        if (output.documentType() != source.documentType()) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_TYPE_MISMATCH", "$",
                    "Target output re-parsed as " + output.documentType()
                            + " instead of the source document type " + source.documentType() + "."));
            return new VerificationOutcome(false, diagnostics);
        }
        if (reparsed.diagnostics() != null) {
            reparsed.diagnostics().stream()
                    .filter(diag -> diag.severity() == DiagnosticSeverity.ERROR)
                    .forEach(diag -> diagnostics.add(ConversionDiagnostic.warning(
                            "POST_CONVERSION_REPARSE_ERROR", diag.fieldPath(),
                            "Re-parsing the converted output reported [" + diag.code() + "]: " + diag.message())));
        }
        FormatDescriptor target = targetCodec.descriptor();
        if (source instanceof CanonicalInvoice src && output instanceof CanonicalInvoice out) {
            verifyInvoice(src, out, target, diagnostics);
        } else if (source instanceof CanonicalOrder src && output instanceof CanonicalOrder out) {
            verifyOrder(src, out, target, diagnostics);
        } else {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_TYPE_MISMATCH", "$",
                    "Target output re-parsed as " + output.getClass().getSimpleName()
                            + " instead of " + source.getClass().getSimpleName() + "."));
            return new VerificationOutcome(false, diagnostics);
        }
        foldConversionDiagnostics(conversionDiagnostics,
                reparsed.diagnostics() != null ? reparsed.diagnostics() : List.of(), diagnostics);
        return new VerificationOutcome(diagnostics.isEmpty(), diagnostics);
    }

    /**
     * Folds diagnostics that already disqualify full verification into explicit
     * {@code POST_CONVERSION_*} warnings, so {@code verified=false} always comes with a
     * stated reason: ERROR diagnostics the conversion proceeded despite (best-effort mode),
     * invented defaults for missing values ({@code MISSING_VALUE_DEFAULTED}, whether
     * announced during the conversion or only when re-parsing the output), and
     * {@code LOSS_*} warnings for fields the target format cannot carry.
     */
    private void foldConversionDiagnostics(List<ConversionDiagnostic> conversionDiagnostics,
                                           List<ConversionDiagnostic> reparseDiagnostics,
                                           List<ConversionDiagnostic> diagnostics) {
        List<ConversionDiagnostic> conversion = conversionDiagnostics != null
                ? conversionDiagnostics : List.of();

        List<ConversionDiagnostic> errors = conversion.stream()
                .filter(diag -> diag.severity() == DiagnosticSeverity.ERROR)
                .toList();
        if (!errors.isEmpty()) {
            String errorCodes = errors.stream()
                    .map(ConversionDiagnostic::code)
                    .distinct()
                    .collect(Collectors.joining(", "));
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ERROR_DIAGNOSTICS", "$",
                    "Conversion proceeded despite " + errors.size() + " ERROR diagnostic(s) ("
                            + errorCodes + "), so the output is not fully verified even where "
                            + "the checked attributes match."));
        }

        List<String> defaultedPaths = new ArrayList<>();
        conversion.stream()
                .filter(diag -> "MISSING_VALUE_DEFAULTED".equals(diag.code()))
                .map(ConversionDiagnostic::fieldPath)
                .forEach(path -> {
                    if (!defaultedPaths.contains(path)) {
                        defaultedPaths.add(path);
                    }
                });
        reparseDiagnostics.stream()
                .filter(diag -> "MISSING_VALUE_DEFAULTED".equals(diag.code()))
                .map(ConversionDiagnostic::fieldPath)
                .forEach(path -> {
                    if (!defaultedPaths.contains(path)) {
                        defaultedPaths.add(path);
                    }
                });
        if (!defaultedPaths.isEmpty()) {
            String paths = defaultedPaths.stream().limit(8).collect(Collectors.joining(", "))
                    + (defaultedPaths.size() > 8 ? ", ..." : "");
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_DEFAULTED_VALUES", "$",
                    "Conversion invented default value(s) for missing field(s) (" + paths
                            + ") [MISSING_VALUE_DEFAULTED], so the output is not fully verified "
                            + "even where the checked attributes match."));
        }

        String lossCodes = conversion.stream()
                .filter(diag -> diag.code() != null && diag.code().startsWith("LOSS_"))
                .map(ConversionDiagnostic::code)
                .distinct()
                .collect(Collectors.joining(", "));
        if (!lossCodes.isEmpty()) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_LOSSY_CONVERSION", "$",
                    "Conversion is lossy (" + lossCodes + "), so the output is not fully verified "
                            + "even where the checked attributes match."));
        }
    }

    private void verifyInvoice(CanonicalInvoice src, CanonicalInvoice out,
                               FormatDescriptor target, List<ConversionDiagnostic> d) {
        verifyCommon(src.documentNumber(), out.documentNumber(), src.currencyCode(), out.currencyCode(),
                src.seller(), out.seller(), src.buyer(), out.buyer(), d);
        verifyDate(src.issueDate(), out.issueDate(), "issueDate", d);
        verifyDate(src.dueDate(), out.dueDate(), "dueDate", d);
        if (target.supports(FormatCapability.BANK_ACCOUNT) || target.supports(FormatCapability.QR_REFERENCE)) {
            verifyPaymentMeans(src.paymentMeans(), out.paymentMeans(), d);
        }
        if (target.supports(FormatCapability.PAYMENT_TERMS)) {
            verifyPaymentTerms(src.paymentTerms(), out.paymentTerms(), d);
        }
        if (target.supports(FormatCapability.BUYER_REFERENCE)) {
            verifyReference(src.buyerReference(), out.buyerReference(), "buyerReference", d);
        }
        if (target.supports(FormatCapability.ORDER_REFERENCE)) {
            verifyReference(src.orderReference(), out.orderReference(), "orderReference", d);
        }
        if (target.supports(FormatCapability.CREDIT_NOTE) && src.typeCode() != out.typeCode()) {
            d.add(mismatch("typeCode", "Converted typeCode (" + out.typeCode()
                    + ") differs from source (" + src.typeCode() + ")."));
        }
        verifyAmount(src.totals(), out.totals(), MonetaryTotals::payableAmount, "totals.payableAmount", d);
        if (target.supports(FormatCapability.TAX_BREAKDOWN)) {
            verifyAmount(src.totals(), out.totals(), MonetaryTotals::taxTotalAmount, "totals.taxTotalAmount", d);
            verifyAmount(src.totals(), out.totals(), MonetaryTotals::taxInclusiveAmount, "totals.taxInclusiveAmount", d);
        }
        if (target.supports(FormatCapability.LINE_ITEMS)) {
            verifyAmount(src.totals(), out.totals(), MonetaryTotals::lineExtensionAmount,
                    "totals.lineExtensionAmount", d);
            verifyInvoiceLines(src.lineItems(), out.lineItems(), d);
        }
    }

    private void verifyOrder(CanonicalOrder src, CanonicalOrder out,
                             FormatDescriptor target, List<ConversionDiagnostic> d) {
        verifyCommon(src.documentNumber(), out.documentNumber(), src.currencyCode(), out.currencyCode(),
                src.seller(), out.seller(), src.buyer(), out.buyer(), d);
        verifyDate(src.issueDate(), out.issueDate(), "issueDate", d);
        if (target.supports(FormatCapability.BUYER_REFERENCE)) {
            verifyReference(src.buyerReference(), out.buyerReference(), "buyerReference", d);
        }
        verifyAmount(src.totals(), out.totals(), MonetaryTotals::payableAmount, "totals.payableAmount", d);
        if (target.supports(FormatCapability.LINE_ITEMS)) {
            verifyAmount(src.totals(), out.totals(), MonetaryTotals::lineExtensionAmount,
                    "totals.lineExtensionAmount", d);
            verifyOrderLines(src.lineItems(), out.lineItems(), d);
        }
    }

    private void verifyCommon(String srcNumber, String outNumber, String srcCurrency, String outCurrency,
                              Party srcSeller, Party outSeller, Party srcBuyer, Party outBuyer,
                              List<ConversionDiagnostic> d) {
        if (nonBlank(srcNumber) && !Objects.equals(srcNumber, outNumber)) {
            d.add(mismatch("documentNumber", "Converted documentNumber '" + outNumber
                    + "' does not match source '" + srcNumber + "'."));
        }
        if (nonBlank(srcCurrency) && (outCurrency == null || !srcCurrency.equalsIgnoreCase(outCurrency))) {
            d.add(mismatch("currencyCode", "Converted currencyCode '" + outCurrency
                    + "' does not match source '" + srcCurrency + "'."));
        }
        verifyPartyName(srcSeller, outSeller, "seller.name", d);
        verifyPartyName(srcBuyer, outBuyer, "buyer.name", d);
    }

    private void verifyPartyName(Party src, Party out, String path, List<ConversionDiagnostic> d) {
        if (src != null && nonBlank(src.name()) && (out == null || !src.name().equals(out.name()))) {
            d.add(mismatch(path, "Converted " + path + " does not match source '" + src.name() + "'."));
        }
    }

    private void verifyDate(LocalDate src, LocalDate out, String path, List<ConversionDiagnostic> d) {
        if (src != null && !src.equals(out)) {
            d.add(mismatch(path, "Converted " + path + " (" + out + ") differs from source (" + src + ")."));
        }
    }

    private void verifyPaymentMeans(PaymentMeans src, PaymentMeans out, List<ConversionDiagnostic> d) {
        if (src == null) {
            return;
        }
        String srcIban = src.bankAccount() != null ? src.bankAccount().normalizedIban() : null;
        if (nonBlank(srcIban)) {
            String outIban = out != null && out.bankAccount() != null
                    ? out.bankAccount().normalizedIban() : null;
            if (!srcIban.equals(outIban)) {
                d.add(mismatch("paymentMeans.bankAccount.iban",
                        "Converted IBAN '" + outIban + "' does not match source '" + srcIban + "'."));
            }
        }
        verifyReference(src.paymentReference(), out != null ? out.paymentReference() : null,
                "paymentMeans.paymentReference", d);
        verifyReference(src.referenceType(), out != null ? out.referenceType() : null,
                "paymentMeans.referenceType", d);
        verifyReference(src.paymentMeansCode(), out != null ? out.paymentMeansCode() : null,
                "paymentMeans.paymentMeansCode", d);
    }

    private void verifyPaymentTerms(PaymentTerms src, PaymentTerms out, List<ConversionDiagnostic> d) {
        if (src == null) {
            return;
        }
        verifyDate(src.dueDate(), out != null ? out.dueDate() : null, "paymentTerms.dueDate", d);
        if (src.netDays() != null && !src.netDays().equals(out != null ? out.netDays() : null)) {
            d.add(mismatch("paymentTerms.netDays", "Converted paymentTerms.netDays ("
                    + (out != null ? out.netDays() : null) + ") differs from source (" + src.netDays() + ")."));
        }
        verifyValue(src.discountPercent(), out != null ? out.discountPercent() : null,
                AMOUNT_TOLERANCE, "paymentTerms.discountPercent", d);
        if (src.discountDays() != null && !src.discountDays().equals(out != null ? out.discountDays() : null)) {
            d.add(mismatch("paymentTerms.discountDays", "Converted paymentTerms.discountDays ("
                    + (out != null ? out.discountDays() : null) + ") differs from source ("
                    + src.discountDays() + ")."));
        }
    }

    private void verifyReference(String src, String out, String path, List<ConversionDiagnostic> d) {
        if (nonBlank(src) && !src.equals(out)) {
            d.add(mismatch(path, "Converted " + path + " '" + out + "' does not match source '" + src + "'."));
        }
    }

    private void verifyAmount(MonetaryTotals src, MonetaryTotals out,
                              Function<MonetaryTotals, BigDecimal> field, String path,
                              List<ConversionDiagnostic> d) {
        BigDecimal srcAmount = src != null ? field.apply(src) : null;
        if (srcAmount != null) {
            verifyValue(srcAmount, out != null ? field.apply(out) : null, AMOUNT_TOLERANCE, path, d);
        }
    }

    private void verifyInvoiceLines(List<LineItem> src, List<LineItem> out, List<ConversionDiagnostic> d) {
        if (src.isEmpty()) {
            return;
        }
        if (src.size() != out.size()) {
            d.add(mismatch("lineItems", "Converted line item count (" + out.size()
                    + ") differs from source (" + src.size() + ")."));
            return;
        }
        for (int i = 0; i < src.size(); i++) {
            LineItem s = src.get(i);
            LineItem o = out.get(i);
            String prefix = "lineItems[" + i + "].";
            verifyValue(s.lineExtensionAmount(), o.lineExtensionAmount(), AMOUNT_TOLERANCE,
                    prefix + "lineExtensionAmount", d);
            verifyValue(s.quantity(), o.quantity(), QUANTITY_TOLERANCE, prefix + "quantity", d);
            if (nonBlank(s.name()) && !s.name().equals(o.name())) {
                d.add(mismatch(prefix + "name", "Converted line item name '" + o.name()
                        + "' does not match source '" + s.name() + "'."));
            }
            if (s.taxRatePercent() != null && o.taxRatePercent() != null) {
                verifyValue(s.taxRatePercent(), o.taxRatePercent(), AMOUNT_TOLERANCE,
                        prefix + "taxRatePercent", d);
            }
        }
    }

    private void verifyOrderLines(List<OrderLineItem> src, List<OrderLineItem> out, List<ConversionDiagnostic> d) {
        if (src.isEmpty()) {
            return;
        }
        if (src.size() != out.size()) {
            d.add(mismatch("lineItems", "Converted line item count (" + out.size()
                    + ") differs from source (" + src.size() + ")."));
            return;
        }
        for (int i = 0; i < src.size(); i++) {
            OrderLineItem s = src.get(i);
            OrderLineItem o = out.get(i);
            String prefix = "lineItems[" + i + "].";
            verifyValue(s.lineExtensionAmount(), o.lineExtensionAmount(), AMOUNT_TOLERANCE,
                    prefix + "lineExtensionAmount", d);
            verifyValue(s.quantity(), o.quantity(), QUANTITY_TOLERANCE, prefix + "quantity", d);
            if (nonBlank(s.name()) && !s.name().equals(o.name())) {
                d.add(mismatch(prefix + "name", "Converted line item name '" + o.name()
                        + "' does not match source '" + s.name() + "'."));
            }
        }
    }

    private void verifyValue(BigDecimal src, BigDecimal out, BigDecimal tolerance,
                             String path, List<ConversionDiagnostic> d) {
        if (src == null) {
            return;
        }
        if (out == null || src.subtract(out).abs().compareTo(tolerance) > 0) {
            d.add(mismatch(path, "Converted " + path + " (" + out + ") differs from source (" + src + ")."));
        }
    }

    private static ConversionDiagnostic mismatch(String path, String message) {
        return ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", path, message);
    }

    private static boolean nonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
