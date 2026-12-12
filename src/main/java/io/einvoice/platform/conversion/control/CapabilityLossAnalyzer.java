package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.ArrayList;
import java.util.List;

/**
 * Analyzes semantic fields populated in a BusinessDocument against the target format's declared capabilities,
 * producing transparent loss-of-fidelity warnings before serialization.
 */
@ApplicationScoped
public class CapabilityLossAnalyzer {

    public List<ConversionDiagnostic> analyze(BusinessDocument document, FormatDescriptor target) {
        return switch (document) {
            case CanonicalInvoice invoice -> analyzeInvoice(invoice, target);
            case CanonicalOrder order -> analyzeOrder(order, target);
        };
    }

    private List<ConversionDiagnostic> analyzeInvoice(CanonicalInvoice invoice, FormatDescriptor target) {
        List<ConversionDiagnostic> warnings = new ArrayList<>();

        if (!invoice.lineItems().isEmpty() && !target.supports(FormatCapability.LINE_ITEMS)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_LINE_ITEMS", "lineItems",
                    target.displayName() + " does not support individual line items; "
                            + invoice.lineItems().size() + " line item(s) will be omitted."));
        }
        if (!invoice.taxSubtotals().isEmpty() && !target.supports(FormatCapability.TAX_BREAKDOWN)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_TAX_BREAKDOWN", "taxSubtotals",
                    target.displayName() + " does not carry full tax breakdowns; tax summary details may be simplified or omitted."));
        }
        if (invoice.taxSubtotals().size() > 1 && !target.supports(FormatCapability.MULTIPLE_TAX_RATES)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_MULTIPLE_TAX_RATES", "taxSubtotals",
                    target.displayName() + " has limited support for multiple VAT rates ("
                            + invoice.taxSubtotals().size() + " tax subtotals present)."));
        }
        if (!invoice.allowancesCharges().isEmpty() && !target.supports(FormatCapability.ALLOWANCES_CHARGES)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_ALLOWANCES_CHARGES", "allowancesCharges",
                    target.displayName() + " does not natively represent document-level allowances/charges ("
                            + invoice.allowancesCharges().size() + " present)."));
        }
        if (invoice.billingPeriod() != null && !target.supports(FormatCapability.BILLING_PERIOD)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_BILLING_PERIOD", "billingPeriod",
                    target.displayName() + " does not have a dedicated billing period field."));
        }
        if (invoice.deliveryParty() != null && !target.supports(FormatCapability.DELIVERY_PARTY)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_DELIVERY_PARTY", "deliveryParty",
                    target.displayName() + " does not carry a separate delivery party address."));
        }
        if (invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE && !target.supports(FormatCapability.CREDIT_NOTE)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_CREDIT_NOTE_TYPE", "typeCode",
                    target.displayName() + " is a payment/invoice format that cannot distinguish a Credit Note (381)."));
        }
        if (invoice.paymentMeans() != null
                && invoice.paymentMeans().paymentMeansCode() != null
                && !invoice.paymentMeans().paymentMeansCode().isBlank()
                && !PaymentMeans.CODE_CREDIT_TRANSFER.equals(invoice.paymentMeans().paymentMeansCode().trim())
                && !target.supports(FormatCapability.PAYMENT_MEANS_CODE)) {
            // Only UBL/CII carry the UNCL 4461 payment-means code; the other
            // codecs hardcode 30 (credit transfer) on parse, so e.g. a SEPA
            // code 58 would be silently downgraded without this warning.
            warnings.add(ConversionDiagnostic.warning("LOSS_PAYMENT_MEANS_CODE", "paymentMeans.paymentMeansCode",
                    target.displayName() + " does not carry a payment-means code; code "
                            + invoice.paymentMeans().paymentMeansCode().trim()
                            + " will be downgraded to " + PaymentMeans.CODE_CREDIT_TRANSFER + " (credit transfer)."));
        }
        if (invoice.seller() != null && invoice.seller().electronicAddress() != null
                && !target.supports(FormatCapability.ELECTRONIC_ADDRESS)) {
            warnings.add(ConversionDiagnostic.info("LOSS_ELECTRONIC_ADDRESS", "seller.electronicAddress",
                    target.displayName() + " does not map electronic endpoint IDs (EAS/GLN)."));
        }
        return warnings;
    }

    private List<ConversionDiagnostic> analyzeOrder(CanonicalOrder order, FormatDescriptor target) {
        List<ConversionDiagnostic> warnings = new ArrayList<>();
        if (order.deliveryParty() != null && !target.supports(FormatCapability.DELIVERY_PARTY)) {
            warnings.add(ConversionDiagnostic.warning("LOSS_DELIVERY_PARTY", "deliveryParty",
                    target.displayName() + " does not carry a separate delivery party."));
        }
        return warnings;
    }
}
