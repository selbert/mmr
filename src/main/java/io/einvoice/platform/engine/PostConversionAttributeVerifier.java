package io.einvoice.platform.engine;

import io.einvoice.platform.model.BusinessDocument;
import io.einvoice.platform.model.CanonicalInvoice;
import io.einvoice.platform.spi.ConversionDiagnostic;
import io.einvoice.platform.spi.FormatCapability;
import io.einvoice.platform.spi.FormatCodec;
import io.einvoice.platform.spi.FormatDescriptor;
import io.einvoice.platform.spi.ParseResult;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Post-conversion verification step: re-parses the serialized target output and verifies that
 * core business attributes preserved their values according to the target format's capabilities.
 */
@ApplicationScoped
public class PostConversionAttributeVerifier {

    private static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.01");

    public record VerificationOutcome(
            boolean verified,
            List<ConversionDiagnostic> diagnostics
    ) {
        public VerificationOutcome {
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        }
    }

    public VerificationOutcome verify(BusinessDocument source, byte[] serializedBytes, FormatCodec targetCodec) {
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        ParseResult<? extends BusinessDocument> reparsed;
        try {
            reparsed = targetCodec.parse(serializedBytes, source.documentType());
        } catch (Exception e) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_REPARSE_FAILED", "$",
                    "Target output could not be re-parsed for attribute verification: " + e.getMessage()));
            return new VerificationOutcome(false, diagnostics);
        }

        if (source instanceof CanonicalInvoice srcInv && reparsed.document() instanceof CanonicalInvoice outInv) {
            verifyInvoiceAttributes(srcInv, outInv, targetCodec.descriptor(), diagnostics);
        }

        return new VerificationOutcome(diagnostics.isEmpty(), diagnostics);
    }

    private void verifyInvoiceAttributes(CanonicalInvoice src, CanonicalInvoice out,
                                         FormatDescriptor target, List<ConversionDiagnostic> diagnostics) {
        if (nonBlank(src.documentNumber()) && !Objects.equals(src.documentNumber(), out.documentNumber())) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "documentNumber",
                    "Converted documentNumber '" + out.documentNumber() + "' does not match source '" + src.documentNumber() + "'."));
        }
        if (nonBlank(src.currencyCode()) && !src.currencyCode().equalsIgnoreCase(out.currencyCode())) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "currencyCode",
                    "Converted currencyCode '" + out.currencyCode() + "' does not match source '" + src.currencyCode() + "'."));
        }
        if (src.seller() != null && nonBlank(src.seller().name())
                && (out.seller() == null || !src.seller().name().equals(out.seller().name()))) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "seller.name",
                    "Converted seller name does not match source '" + src.seller().name() + "'."));
        }
        if (src.buyer() != null && nonBlank(src.buyer().name())
                && (out.buyer() == null || !src.buyer().name().equals(out.buyer().name()))) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "buyer.name",
                    "Converted buyer name does not match source '" + src.buyer().name() + "'."));
        }
        if (src.totals() != null && src.totals().payableAmount() != null) {
            BigDecimal outPayable = out.totals() != null ? out.totals().payableAmount() : null;
            if (outPayable == null || src.totals().payableAmount().subtract(outPayable).abs().compareTo(AMOUNT_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "totals.payableAmount",
                        "Converted payableAmount (" + outPayable + ") differs from source (" + src.totals().payableAmount() + ")."));
            }
        }
        if (target.supports(FormatCapability.CREDIT_NOTE) && src.typeCode() != out.typeCode()) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "typeCode",
                    "Converted typeCode (" + out.typeCode() + ") differs from source (" + src.typeCode() + ")."));
        }
        if (target.supports(FormatCapability.LINE_ITEMS) && !src.lineItems().isEmpty()
                && src.lineItems().size() != out.lineItems().size()) {
            diagnostics.add(ConversionDiagnostic.warning("POST_CONVERSION_ATTRIBUTE_MISMATCH", "lineItems",
                    "Converted line item count (" + out.lineItems().size() + ") differs from source (" + src.lineItems().size() + ")."));
        }
    }

    private static boolean nonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
