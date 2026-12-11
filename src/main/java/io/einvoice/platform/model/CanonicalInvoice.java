package io.einvoice.platform.model;

import io.einvoice.platform.model.common.AllowanceCharge;
import io.einvoice.platform.model.common.BillingPeriod;
import io.einvoice.platform.model.common.DocumentReference;
import io.einvoice.platform.model.common.LineItem;
import io.einvoice.platform.model.common.MonetaryTotals;
import io.einvoice.platform.model.common.Party;
import io.einvoice.platform.model.common.PaymentMeans;
import io.einvoice.platform.model.common.PaymentTerms;
import io.einvoice.platform.model.common.TaxSubtotal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Canonical EN 16931-inspired invoice representation acting as the hub of the N-to-M converter platform.
 */
public record CanonicalInvoice(
        String documentNumber,
        InvoiceTypeCode typeCode,
        LocalDate issueDate,
        LocalDate dueDate,
        LocalDate taxPointDate,
        String currencyCode,
        String buyerReference,
        String orderReference,
        String contractReference,
        String despatchAdviceReference,
        BillingPeriod billingPeriod,
        Party seller,
        Party buyer,
        Party deliveryParty,
        PaymentMeans paymentMeans,
        PaymentTerms paymentTerms,
        List<LineItem> lineItems,
        List<AllowanceCharge> allowancesCharges,
        List<TaxSubtotal> taxSubtotals,
        MonetaryTotals totals,
        List<String> notes,
        List<DocumentReference> additionalReferences
) implements BusinessDocument {

    public CanonicalInvoice {
        typeCode = typeCode == null ? InvoiceTypeCode.COMMERCIAL_INVOICE : typeCode;
        lineItems = lineItems == null ? List.of() : List.copyOf(lineItems);
        allowancesCharges = allowancesCharges == null ? List.of() : List.copyOf(allowancesCharges);
        taxSubtotals = taxSubtotals == null ? List.of() : List.copyOf(taxSubtotals);
        notes = notes == null ? List.of() : List.copyOf(notes);
        additionalReferences = additionalReferences == null ? List.of() : List.copyOf(additionalReferences);
    }

    @Override
    public DocumentType documentType() {
        return DocumentType.INVOICE;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String documentNumber;
        private InvoiceTypeCode typeCode = InvoiceTypeCode.COMMERCIAL_INVOICE;
        private LocalDate issueDate;
        private LocalDate dueDate;
        private LocalDate taxPointDate;
        private String currencyCode;
        private String buyerReference;
        private String orderReference;
        private String contractReference;
        private String despatchAdviceReference;
        private BillingPeriod billingPeriod;
        private Party seller;
        private Party buyer;
        private Party deliveryParty;
        private PaymentMeans paymentMeans;
        private PaymentTerms paymentTerms;
        private final List<LineItem> lineItems = new ArrayList<>();
        private final List<AllowanceCharge> allowancesCharges = new ArrayList<>();
        private final List<TaxSubtotal> taxSubtotals = new ArrayList<>();
        private MonetaryTotals totals;
        private final List<String> notes = new ArrayList<>();
        private final List<DocumentReference> additionalReferences = new ArrayList<>();

        public Builder documentNumber(String v) { this.documentNumber = v; return this; }
        public Builder typeCode(InvoiceTypeCode v) { this.typeCode = v; return this; }
        public Builder issueDate(LocalDate v) { this.issueDate = v; return this; }
        public Builder dueDate(LocalDate v) { this.dueDate = v; return this; }
        public Builder taxPointDate(LocalDate v) { this.taxPointDate = v; return this; }
        public Builder currencyCode(String v) { this.currencyCode = v; return this; }
        public Builder buyerReference(String v) { this.buyerReference = v; return this; }
        public Builder orderReference(String v) { this.orderReference = v; return this; }
        public Builder contractReference(String v) { this.contractReference = v; return this; }
        public Builder despatchAdviceReference(String v) { this.despatchAdviceReference = v; return this; }
        public Builder billingPeriod(BillingPeriod v) { this.billingPeriod = v; return this; }
        public Builder seller(Party v) { this.seller = v; return this; }
        public Builder buyer(Party v) { this.buyer = v; return this; }
        public Builder deliveryParty(Party v) { this.deliveryParty = v; return this; }
        public Builder paymentMeans(PaymentMeans v) { this.paymentMeans = v; return this; }
        public Builder paymentTerms(PaymentTerms v) { this.paymentTerms = v; return this; }
        public Builder addLineItem(LineItem item) { if (item != null) this.lineItems.add(item); return this; }
        public Builder lineItems(List<LineItem> items) { this.lineItems.clear(); if (items != null) this.lineItems.addAll(items); return this; }
        public Builder addAllowanceCharge(AllowanceCharge ac) { if (ac != null) this.allowancesCharges.add(ac); return this; }
        public Builder allowancesCharges(List<AllowanceCharge> list) { this.allowancesCharges.clear(); if (list != null) this.allowancesCharges.addAll(list); return this; }
        public Builder addTaxSubtotal(TaxSubtotal ts) { if (ts != null) this.taxSubtotals.add(ts); return this; }
        public Builder taxSubtotals(List<TaxSubtotal> list) { this.taxSubtotals.clear(); if (list != null) this.taxSubtotals.addAll(list); return this; }
        public Builder totals(MonetaryTotals v) { this.totals = v; return this; }
        public Builder addNote(String note) { if (note != null && !note.isBlank()) this.notes.add(note); return this; }
        public Builder notes(List<String> list) { this.notes.clear(); if (list != null) this.notes.addAll(list); return this; }
        public Builder addReference(DocumentReference ref) { if (ref != null) this.additionalReferences.add(ref); return this; }
        public Builder additionalReferences(List<DocumentReference> list) { this.additionalReferences.clear(); if (list != null) this.additionalReferences.addAll(list); return this; }

        public CanonicalInvoice build() {
            return new CanonicalInvoice(
                    documentNumber, typeCode, issueDate, dueDate, taxPointDate, currencyCode,
                    buyerReference, orderReference, contractReference, despatchAdviceReference,
                    billingPeriod, seller, buyer, deliveryParty, paymentMeans, paymentTerms,
                    lineItems, allowancesCharges, taxSubtotals, totals, notes, additionalReferences
            );
        }
    }
}
