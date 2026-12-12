package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.conversion.entity.ParseResult;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Post-conversion verification: re-parses the serialized target output and checks that core
 * business attributes survived, according to the target format's capabilities.
 *
 * <p>{@code verified=true} requires the output to actually re-parse into a document of the
 * same type with every checked attribute matching. Output that re-parses to nothing, or to
 * the wrong document type, is reported as not verified instead of silently passing because
 * there was nothing to compare (previously the case for orders and null documents).</p>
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
                    "Target output could not be re-parsed for attribute verification: " + e.getMessage()));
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
        return new VerificationOutcome(diagnostics.isEmpty(), diagnostics);
    }

    private void verifyInvoice(CanonicalInvoice src, CanonicalInvoice out,
                               FormatDescriptor target, List<ConversionDiagnostic> d) {
        verifyCommon(src.documentNumber(), out.documentNumber(), src.currencyCode(), out.currencyCode(),
                src.seller(), out.seller(), src.buyer(), out.buyer(), d);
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
