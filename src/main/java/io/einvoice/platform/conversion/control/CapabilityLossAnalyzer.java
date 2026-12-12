package io.einvoice.platform.conversion.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PaymentMeans;
import io.einvoice.platform.conversion.entity.ConversionDiagnostic;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.ArrayList;
import java.util.List;

/**
 * Analyzes semantic fields populated in a BusinessDocument against the target format's declared capabilities,
 * producing transparent loss-of-fidelity warnings before serialization. Every capability has a field-level
 * check here: a populated field the target cannot carry must warn instead of being dropped silently.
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
            warnings.add(loss("LOSS_LINE_ITEMS", "lineItems", target,
                    "does not support individual line items; "
                            + invoice.lineItems().size() + " line item(s) will be omitted."));
        }
        if (!invoice.taxSubtotals().isEmpty() && !target.supports(FormatCapability.TAX_BREAKDOWN)) {
            warnings.add(loss("LOSS_TAX_BREAKDOWN", "taxSubtotals", target,
                    "does not carry full tax breakdowns; tax summary details may be simplified or omitted."));
        }
        if (invoice.taxSubtotals().size() > 1 && !target.supports(FormatCapability.MULTIPLE_TAX_RATES)) {
            warnings.add(loss("LOSS_MULTIPLE_TAX_RATES", "taxSubtotals", target,
                    "has limited support for multiple VAT rates ("
                            + invoice.taxSubtotals().size() + " tax subtotals present)."));
        }
        if (!invoice.allowancesCharges().isEmpty() && !target.supports(FormatCapability.ALLOWANCES_CHARGES)) {
            warnings.add(loss("LOSS_ALLOWANCES_CHARGES", "allowancesCharges", target,
                    "does not natively represent document-level allowances/charges ("
                            + invoice.allowancesCharges().size() + " present)."));
        }
        if (invoice.billingPeriod() != null && !target.supports(FormatCapability.BILLING_PERIOD)) {
            warnings.add(loss("LOSS_BILLING_PERIOD", "billingPeriod", target,
                    "does not have a dedicated billing period field."));
        }
        if (invoice.deliveryParty() != null && !target.supports(FormatCapability.DELIVERY_PARTY)) {
            warnings.add(loss("LOSS_DELIVERY_PARTY", "deliveryParty", target,
                    "does not carry a separate delivery party address."));
        }
        if (invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE && !target.supports(FormatCapability.CREDIT_NOTE)) {
            warnings.add(loss("LOSS_CREDIT_NOTE_TYPE", "typeCode", target,
                    "is a payment/invoice format that cannot distinguish a Credit Note (381)."));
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
        // Seller electronic-address loss is covered by analyzeParty below
        // (all parties), so main's seller-only check is not repeated here.

        // References: each populated reference the target cannot carry warns by name.
        if (present(invoice.orderReference()) && !target.supports(FormatCapability.ORDER_REFERENCE)) {
            warnings.add(loss("LOSS_ORDER_REFERENCE", "orderReference", target,
                    "does not carry an order reference; '" + invoice.orderReference() + "' will be omitted."));
        }
        if (present(invoice.buyerReference()) && !target.supports(FormatCapability.BUYER_REFERENCE)) {
            warnings.add(loss("LOSS_BUYER_REFERENCE", "buyerReference", target,
                    "does not carry a buyer reference; '" + invoice.buyerReference() + "' will be omitted."));
        }
        if (present(invoice.contractReference()) && !target.supports(FormatCapability.CONTRACT_REFERENCE)) {
            warnings.add(loss("LOSS_CONTRACT_REFERENCE", "contractReference", target,
                    "does not carry a contract reference; '" + invoice.contractReference() + "' will be omitted."));
        }
        if (present(invoice.despatchAdviceReference())
                && !target.supports(FormatCapability.DESPATCH_ADVICE_REFERENCE)) {
            warnings.add(loss("LOSS_DESPATCH_ADVICE_REFERENCE", "despatchAdviceReference", target,
                    "does not carry a despatch advice reference; '"
                            + invoice.despatchAdviceReference() + "' will be omitted."));
        }
        if (!invoice.additionalReferences().isEmpty()
                && !target.supports(FormatCapability.ADDITIONAL_REFERENCES)) {
            warnings.add(loss("LOSS_ADDITIONAL_REFERENCES", "additionalReferences", target,
                    "does not carry additional document references ("
                            + invoice.additionalReferences().size() + " present)."));
        }
        if (invoice.taxPointDate() != null && !target.supports(FormatCapability.TAX_POINT_DATE)) {
            warnings.add(loss("LOSS_TAX_POINT_DATE", "taxPointDate", target,
                    "does not carry a tax point date; " + invoice.taxPointDate() + " will be omitted."));
        }
        if (!invoice.notes().isEmpty() && !target.supports(FormatCapability.NOTES)) {
            warnings.add(loss("LOSS_NOTES", "notes", target,
                    "does not carry document notes (" + invoice.notes().size() + " present)."));
        }

        // Payment data.
        if (invoice.paymentTerms() != null && hasPaymentTerms(invoice)
                && !target.supports(FormatCapability.PAYMENT_TERMS)) {
            warnings.add(loss("LOSS_PAYMENT_TERMS", "paymentTerms", target,
                    "does not carry payment terms; due date, net days and discount terms will be omitted."));
        }
        if (invoice.paymentMeans() != null) {
            var bankAccount = invoice.paymentMeans().bankAccount();
            if (bankAccount != null && (present(bankAccount.iban()) || present(bankAccount.bic())
                    || present(bankAccount.accountName()) || present(bankAccount.bankName()))
                    && !target.supports(FormatCapability.BANK_ACCOUNT)) {
                warnings.add(loss("LOSS_BANK_ACCOUNT", "paymentMeans.bankAccount", target,
                        "does not carry bank account details; IBAN/BIC will be omitted."));
            } else if (bankAccount != null && (present(bankAccount.bic())
                    || present(bankAccount.accountName()) || present(bankAccount.bankName()))
                    && !target.supports(FormatCapability.BANK_ACCOUNT_DETAILS)) {
                warnings.add(loss("LOSS_BANK_ACCOUNT_DETAILS", "paymentMeans.bankAccount", target,
                        "carries the IBAN only; BIC, account name and bank name will be omitted."));
            }
            String referenceType = invoice.paymentMeans().referenceType();
            if (present(invoice.paymentMeans().paymentReference())
                    && referenceType != null
                    && (referenceType.equalsIgnoreCase("QRR") || referenceType.equalsIgnoreCase("SCOR"))
                    && !target.supports(FormatCapability.QR_REFERENCE)) {
                warnings.add(loss("LOSS_QR_REFERENCE", "paymentMeans.paymentReference", target,
                        "does not carry structured " + referenceType.toUpperCase()
                                + " payment references; the reference type will be lost."));
            }
        }

        // Party data: contacts, tax registrations and electronic addresses for every party.
        // A QR_REFERENCE target (Swiss QR-bill) carries the seller VAT id in Swico S1 field 30
        // and the codec itself warns when that id is not Swiss, so do not warn twice for the seller.
        analyzeParty(warnings, "seller", invoice.seller(), target,
                target.supports(FormatCapability.QR_REFERENCE));
        analyzeParty(warnings, "buyer", invoice.buyer(), target, false);
        analyzeParty(warnings, "deliveryParty", invoice.deliveryParty(), target, false);
        return warnings;
    }

    private List<ConversionDiagnostic> analyzeOrder(CanonicalOrder order, FormatDescriptor target) {
        List<ConversionDiagnostic> warnings = new ArrayList<>();
        if (!order.lineItems().isEmpty() && !target.supports(FormatCapability.LINE_ITEMS)) {
            warnings.add(loss("LOSS_LINE_ITEMS", "lineItems", target,
                    "does not support individual line items; "
                            + order.lineItems().size() + " line item(s) will be omitted."));
        }
        if (order.deliveryParty() != null && !target.supports(FormatCapability.DELIVERY_PARTY)) {
            warnings.add(loss("LOSS_DELIVERY_PARTY", "deliveryParty", target,
                    "does not carry a separate delivery party."));
        }
        if (present(order.buyerReference()) && !target.supports(FormatCapability.BUYER_REFERENCE)) {
            warnings.add(loss("LOSS_BUYER_REFERENCE", "buyerReference", target,
                    "does not carry a buyer reference; '" + order.buyerReference() + "' will be omitted."));
        }
        if (present(order.contractReference()) && !target.supports(FormatCapability.CONTRACT_REFERENCE)) {
            warnings.add(loss("LOSS_CONTRACT_REFERENCE", "contractReference", target,
                    "does not carry a contract reference; '" + order.contractReference() + "' will be omitted."));
        }
        if (!order.notes().isEmpty() && !target.supports(FormatCapability.NOTES)) {
            warnings.add(loss("LOSS_NOTES", "notes", target,
                    "does not carry document notes (" + order.notes().size() + " present)."));
        }
        if (!order.additionalReferences().isEmpty()
                && !target.supports(FormatCapability.ADDITIONAL_REFERENCES)) {
            warnings.add(loss("LOSS_ADDITIONAL_REFERENCES", "additionalReferences", target,
                    "does not carry additional document references ("
                            + order.additionalReferences().size() + " present)."));
        }
        analyzeParty(warnings, "buyer", order.buyer(), target, false);
        analyzeParty(warnings, "seller", order.seller(), target, false);
        analyzeParty(warnings, "deliveryParty", order.deliveryParty(), target, false);
        return warnings;
    }

    private void analyzeParty(List<ConversionDiagnostic> warnings, String field, Party party,
                              FormatDescriptor target, boolean taxRegistrationCarriedElsewhere) {
        if (party == null) {
            return;
        }
        if (party.electronicAddress() != null && present(party.electronicAddress().value())
                && !target.supports(FormatCapability.ELECTRONIC_ADDRESS)) {
            warnings.add(ConversionDiagnostic.info("LOSS_ELECTRONIC_ADDRESS", field + ".electronicAddress",
                    target.displayName() + " does not map electronic endpoint IDs (EAS/GLN)."));
        }
        if (party.contact() != null && !party.contact().isEmpty()
                && !target.supports(FormatCapability.PARTY_CONTACT)) {
            warnings.add(loss("LOSS_PARTY_CONTACT", field + ".contact", target,
                    "does not carry party contact details; the " + field + " contact will be omitted."));
        }
        if (!party.taxRegistrations().isEmpty() && !taxRegistrationCarriedElsewhere
                && !target.supports(FormatCapability.PARTY_TAX_REGISTRATION)) {
            warnings.add(loss("LOSS_PARTY_TAX_REGISTRATION", field + ".taxRegistrations", target,
                    "does not carry party tax registrations; the " + field
                            + " VAT/tax registration will be omitted."));
        }
    }

    private boolean hasPaymentTerms(CanonicalInvoice invoice) {
        var terms = invoice.paymentTerms();
        return present(terms.description()) || terms.dueDate() != null || terms.netDays() != null
                || terms.discountPercent() != null || terms.discountDays() != null;
    }

    private ConversionDiagnostic loss(String code, String field, FormatDescriptor target, String detail) {
        return ConversionDiagnostic.warning(code, field, target.displayName() + " " + detail);
    }

    private boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
