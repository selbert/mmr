package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.BillingPeriod;
import io.einvoice.platform.documents.entity.Contact;
import io.einvoice.platform.documents.entity.ElectronicAddress;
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
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.formats.entity.FormatId;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import jakarta.enterprise.context.ApplicationScoped;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * ZUGFeRD 2.x / Factur-X 1.0 / UN/CEFACT Cross-Industry Invoice (CII D16B) codec.
 */
@ApplicationScoped
public class ZugferdCiiCodec implements FormatCodec {

    public static final String NS_RSM = "urn:un:unece:uncefact:data:standard:CrossIndustryInvoice:100";
    public static final String NS_RAM = "urn:un:unece:uncefact:data:standard:ReusableAggregateBusinessInformationEntity:100";
    public static final String NS_UDT = "urn:un:unece:uncefact:data:standard:UnqualifiedDataType:100";
    public static final String NS_QDT = "urn:un:unece:uncefact:data:standard:QualifiedDataType:100";

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.ZUGFERD_CII,
            "ZUGFeRD / Factur-X (UN/CEFACT CII D16B)",
            "2.3 / EN16931",
            "UN/CEFACT Cross-Industry Invoice XML used by ZUGFeRD 2.x, Factur-X 1.0, and XRechnung CII.",
            "application/xml",
            List.of("application/xml", "text/xml"),
            "xml",
            Set.of(DocumentType.INVOICE),
            EnumSet.of(
                    FormatCapability.LINE_ITEMS,
                    FormatCapability.TAX_BREAKDOWN,
                    FormatCapability.MULTIPLE_TAX_RATES,
                    FormatCapability.ALLOWANCES_CHARGES,
                    FormatCapability.PAYMENT_TERMS,
                    FormatCapability.PAYMENT_MEANS_CODE,
                    FormatCapability.BANK_ACCOUNT,
                    FormatCapability.BILLING_PERIOD,
                    FormatCapability.ORDER_REFERENCE,
                    FormatCapability.BUYER_REFERENCE,
                    FormatCapability.DELIVERY_PARTY,
                    FormatCapability.CREDIT_NOTE,
                    FormatCapability.ELECTRONIC_ADDRESS,
                    FormatCapability.NOTES,
                    FormatCapability.CONTRACT_REFERENCE,
                    FormatCapability.DESPATCH_ADVICE_REFERENCE,
                    FormatCapability.PARTY_CONTACT,
                    FormatCapability.PARTY_TAX_REGISTRATION,
                    FormatCapability.BANK_ACCOUNT_DETAILS
            )
    );

    @Override
    public FormatDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public DetectionResult detect(byte[] rawContent, String fileNameHint) {
        Optional<Document> maybeDoc = XmlHelper.tryParse(rawContent);
        if (maybeDoc.isEmpty()) {
            return DetectionResult.noMatch(FormatId.ZUGFERD_CII);
        }
        Element root = maybeDoc.get().getDocumentElement();
        String ns = root.getNamespaceURI();
        String local = XmlHelper.localName(root);

        if (NS_RSM.equals(ns) && "CrossIndustryInvoice".equals(local)) {
            String guideline = XmlHelper.text(root, "ExchangedDocumentContext",
                    "GuidelineSpecifiedDocumentContextParameter", "ID");
            String version = guideline != null ? guideline : "CII-D16B";
            return new DetectionResult(FormatId.ZUGFERD_CII, DocumentType.INVOICE, 0.99, version,
                    "Matched UN/CEFACT CrossIndustryInvoice namespace and root element");
        }
        if ("CrossIndustryInvoice".equals(local) && XmlHelper.firstChild(root, "SupplyChainTradeTransaction") != null) {
            return new DetectionResult(FormatId.ZUGFERD_CII, DocumentType.INVOICE, 0.90, "CII-D16B",
                    "Matched CrossIndustryInvoice root element");
        }
        return DetectionResult.noMatch(FormatId.ZUGFERD_CII);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        Document doc = XmlHelper.parse(rawContent);
        Element root = doc.getDocumentElement();
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();

        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();

        String guideline = XmlHelper.text(root, "ExchangedDocumentContext",
                "GuidelineSpecifiedDocumentContextParameter", "ID");

        LocalDate issueDate = null;
        Element exDoc = XmlHelper.firstChild(root, "ExchangedDocument");
        if (exDoc != null) {
            builder.documentNumber(XmlHelper.text(exDoc, "ID"));
            builder.typeCode(CodecUtils.parseTypeCode(XmlHelper.text(exDoc, "TypeCode"), diagnostics));
            issueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(exDoc, "IssueDateTime", "DateTimeString"));
            builder.issueDate(issueDate);
            for (Element noteEl : XmlHelper.children(exDoc, "IncludedNote")) {
                builder.addNote(XmlHelper.text(noteEl, "Content"));
            }
        }

        if (exDoc == null) {
            builder.typeCode(CodecUtils.parseTypeCode(null, diagnostics));
        }

        Element tx = XmlHelper.firstChild(root, "SupplyChainTradeTransaction");
        if (tx != null) {
            int lineIdx = 0;
            for (Element lineEl : XmlHelper.children(tx, "IncludedSupplyChainTradeLineItem")) {
                builder.addLineItem(parseLineItem(lineEl, diagnostics, lineIdx++));
            }

            Element agr = XmlHelper.firstChild(tx, "ApplicableHeaderTradeAgreement");
            if (agr != null) {
                builder.buyerReference(XmlHelper.text(agr, "BuyerReference"));
                builder.seller(parseParty(XmlHelper.firstChild(agr, "SellerTradeParty")));
                builder.buyer(parseParty(XmlHelper.firstChild(agr, "BuyerTradeParty")));
                builder.orderReference(XmlHelper.text(agr, "BuyerOrderReferencedDocument", "IssuerAssignedID"));
                builder.contractReference(XmlHelper.text(agr, "ContractReferencedDocument", "IssuerAssignedID"));
            }

            Element del = XmlHelper.firstChild(tx, "ApplicableHeaderTradeDelivery");
            if (del != null) {
                Element shipTo = XmlHelper.firstChild(del, "ShipToTradeParty");
                if (shipTo != null) {
                    builder.deliveryParty(parseParty(shipTo));
                }
                builder.despatchAdviceReference(XmlHelper.text(del, "DespatchAdviceReferencedDocument", "IssuerAssignedID"));
            }

            Element set = XmlHelper.firstChild(tx, "ApplicableHeaderTradeSettlement");
            if (set != null) {
                String paymentRef = XmlHelper.text(set, "PaymentReference");
                String rawCurrency = XmlHelper.text(set, "InvoiceCurrencyCode");
                CodecUtils.warnDefaultedIdentity(diagnostics, rawCurrency, "currencyCode", "\"EUR\"");
                builder.currencyCode(CodecUtils.nonBlankOrDefault(rawCurrency, "EUR"));

                Element pmEl = XmlHelper.firstChild(set, "SpecifiedTradeSettlementPaymentMeans");
                if (pmEl != null || paymentRef != null) {
                    String pmCode = pmEl != null ? XmlHelper.text(pmEl, "TypeCode") : PaymentMeans.CODE_CREDIT_TRANSFER;
                    Element accEl = pmEl != null ? XmlHelper.firstChild(pmEl, "PayeePartyCreditorFinancialAccount") : null;
                    Element instEl = pmEl != null ? XmlHelper.firstChild(pmEl, "PayeeSpecifiedCreditorFinancialInstitution") : null;
                    BankAccount bank = null;
                    if (accEl != null || instEl != null) {
                        bank = new BankAccount(
                                XmlHelper.text(accEl, "IBANID"),
                                XmlHelper.text(instEl, "BICID"),
                                XmlHelper.text(accEl, "AccountName"),
                                null
                        );
                    }
                    String refType = inferRefType(paymentRef);
                    builder.paymentMeans(new PaymentMeans(pmCode, paymentRef, refType, bank, null));
                }

                int subtotalIdx = 0;
                for (Element taxEl : XmlHelper.children(set, "ApplicableTradeTax")) {
                    builder.addTaxSubtotal(new TaxSubtotal(
                            CodecUtils.parseDecimal(XmlHelper.text(taxEl, "BasisAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(taxEl, "CalculatedAmount")),
                            CodecUtils.parseTaxCategory(XmlHelper.text(taxEl, "CategoryCode"), diagnostics,
                                    "taxSubtotals[" + subtotalIdx++ + "].category"),
                            CodecUtils.parseDecimal(XmlHelper.text(taxEl, "RateApplicablePercent")),
                            XmlHelper.text(taxEl, "ExemptionReason")
                    ));
                }

                Element bpEl = XmlHelper.firstChild(set, "BillingSpecifiedPeriod");
                if (bpEl != null) {
                    LocalDate start = CodecUtils.parseFlexibleDate(XmlHelper.text(bpEl, "StartDateTime", "DateTimeString"));
                    LocalDate end = CodecUtils.parseFlexibleDate(XmlHelper.text(bpEl, "EndDateTime", "DateTimeString"));
                    if (start != null || end != null) {
                        builder.billingPeriod(new BillingPeriod(start, end));
                    }
                }

                int allowanceIdx = 0;
                for (Element acEl : XmlHelper.children(set, "SpecifiedTradeAllowanceCharge")) {
                    builder.addAllowanceCharge(parseAllowanceCharge(acEl, diagnostics,
                            "allowancesCharges[" + allowanceIdx++ + "].taxCategory"));
                }

                Element ptEl = XmlHelper.firstChild(set, "SpecifiedTradePaymentTerms");
                if (ptEl != null) {
                    LocalDate due = CodecUtils.parseFlexibleDate(XmlHelper.text(ptEl, "DueDateDateTime", "DateTimeString"));
                    builder.dueDate(due);
                    builder.paymentTerms(new PaymentTerms(XmlHelper.text(ptEl, "Description"), due,
                            CodecUtils.netDaysBetween(issueDate, due), null, null));
                }

                Element sumEl = XmlHelper.firstChild(set, "SpecifiedTradeSettlementHeaderMonetarySummation");
                if (sumEl != null) {
                    builder.totals(new MonetaryTotals(
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "LineTotalAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "AllowanceTotalAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "ChargeTotalAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "TaxBasisTotalAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "TaxTotalAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "GrandTotalAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "TotalPrepaidAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "RoundingAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(sumEl, "DuePayableAmount"))
                    ));
                }
            }
        }

        CanonicalInvoice parsed = builder.build();
        CodecUtils.warnOnMissingParsedValues(parsed, diagnostics);
        return new ParseResult<>(parsed, guideline != null ? guideline : "CII-D16B", diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("ZUGFeRD/CII codec currently supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnOnMissingValuesToSerialize(invoice, diagnostics, "EUR");
        Document doc = XmlHelper.newDocument();

        Element root = doc.createElementNS(NS_RSM, "rsm:CrossIndustryInvoice");
        root.setAttribute("xmlns:ram", NS_RAM);
        root.setAttribute("xmlns:udt", NS_UDT);
        root.setAttribute("xmlns:qdt", NS_QDT);
        doc.appendChild(root);

        String currency = CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "EUR");
        LocalDate issueDate = invoice.issueDate() != null ? invoice.issueDate() : LocalDate.now();

        // ExchangedDocumentContext
        Element ctx = XmlHelper.appendEmptyNS(doc, root, NS_RSM, "rsm:ExchangedDocumentContext");
        Element gParam = XmlHelper.appendEmptyNS(doc, ctx, NS_RAM, "ram:GuidelineSpecifiedDocumentContextParameter");
        XmlHelper.appendNS(doc, gParam, NS_RAM, "ram:ID", "urn:cen.eu:en16931:2017");

        // ExchangedDocument
        Element exDoc = XmlHelper.appendEmptyNS(doc, root, NS_RSM, "rsm:ExchangedDocument");
        XmlHelper.appendNS(doc, exDoc, NS_RAM, "ram:ID", CodecUtils.nonBlankOrDefault(invoice.documentNumber(), "INV-UNKNOWN"));
        XmlHelper.appendNS(doc, exDoc, NS_RAM, "ram:TypeCode", invoice.typeCode().unCode());
        appendDate102(doc, exDoc, NS_RAM, "ram:IssueDateTime", issueDate);
        for (String note : invoice.notes()) {
            Element n = XmlHelper.appendEmptyNS(doc, exDoc, NS_RAM, "ram:IncludedNote");
            XmlHelper.appendNS(doc, n, NS_RAM, "ram:Content", note);
        }

        // SupplyChainTradeTransaction
        Element tx = XmlHelper.appendEmptyNS(doc, root, NS_RSM, "rsm:SupplyChainTradeTransaction");

        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, diagnostics);
        int idx = 1;
        for (int i = 0; i < lines.size(); i++) {
            LineItem item = lines.get(i);
            Element li = XmlHelper.appendEmptyNS(doc, tx, NS_RAM, "ram:IncludedSupplyChainTradeLineItem");
            Element lineDoc = XmlHelper.appendEmptyNS(doc, li, NS_RAM, "ram:AssociatedDocumentLineDocument");
            XmlHelper.appendNS(doc, lineDoc, NS_RAM, "ram:LineID", CodecUtils.nonBlankOrDefault(item.id(), String.valueOf(idx++)));

            Element prod = XmlHelper.appendEmptyNS(doc, li, NS_RAM, "ram:SpecifiedTradeProduct");
            if (item.standardItemId() != null) {
                // No scheme in the canonical model: schemeID 0160 (GTIN) is assumed, not carried over.
                diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                        "lineItems[" + i + "].standardItemId",
                        "lineItems[" + i + "].standardItemId has no scheme in the canonical model; "
                                + "schemeID will be defaulted to \"0160\" (GTIN)."));
                Element gid = XmlHelper.appendNS(doc, prod, NS_RAM, "ram:GlobalID", item.standardItemId());
                if (gid != null) {
                    gid.setAttribute("schemeID", "0160");
                }
            }
            XmlHelper.appendNS(doc, prod, NS_RAM, "ram:SellerAssignedID", item.sellerItemId());
            XmlHelper.appendNS(doc, prod, NS_RAM, "ram:BuyerAssignedID", item.buyerItemId());
            XmlHelper.appendNS(doc, prod, NS_RAM, "ram:Name", CodecUtils.nonBlankOrDefault(item.name(), "Item"));
            XmlHelper.appendNS(doc, prod, NS_RAM, "ram:Description", item.description());

            Element lineAgr = XmlHelper.appendEmptyNS(doc, li, NS_RAM, "ram:SpecifiedLineTradeAgreement");
            if (item.orderLineReference() != null) {
                Element bor = XmlHelper.appendEmptyNS(doc, lineAgr, NS_RAM, "ram:BuyerOrderReferencedDocument");
                XmlHelper.appendNS(doc, bor, NS_RAM, "ram:LineID", item.orderLineReference());
            }
            Element netPrice = XmlHelper.appendEmptyNS(doc, lineAgr, NS_RAM, "ram:NetPriceProductTradePrice");
            XmlHelper.appendNS(doc, netPrice, NS_RAM, "ram:ChargeAmount",
                    CodecUtils.formatAmount(item.unitPrice() != null ? item.unitPrice() : item.lineExtensionAmount()));
            if (item.priceBaseQuantity() != null) {
                Element bq = XmlHelper.appendNS(doc, netPrice, NS_RAM, "ram:BasisQuantity", CodecUtils.formatQuantity(item.priceBaseQuantity()));
                if (bq != null) {
                    bq.setAttribute("unitCode", item.unitCode());
                }
            }

            Element lineDel = XmlHelper.appendEmptyNS(doc, li, NS_RAM, "ram:SpecifiedLineTradeDelivery");
            Element qtyEl = XmlHelper.appendNS(doc, lineDel, NS_RAM, "ram:BilledQuantity", CodecUtils.formatQuantity(item.quantity()));
            if (qtyEl != null) {
                qtyEl.setAttribute("unitCode", item.unitCode());
            }

            Element lineSet = XmlHelper.appendEmptyNS(doc, li, NS_RAM, "ram:SpecifiedLineTradeSettlement");
            Element lineTax = XmlHelper.appendEmptyNS(doc, lineSet, NS_RAM, "ram:ApplicableTradeTax");
            XmlHelper.appendNS(doc, lineTax, NS_RAM, "ram:TypeCode", "VAT");
            XmlHelper.appendNS(doc, lineTax, NS_RAM, "ram:CategoryCode", item.taxCategory().code());
            if (item.taxRatePercent() != null) {
                XmlHelper.appendNS(doc, lineTax, NS_RAM, "ram:RateApplicablePercent", CodecUtils.formatRate(item.taxRatePercent()));
            }
            for (AllowanceCharge ac : item.allowancesCharges()) {
                writeAllowanceCharge(doc, lineSet, ac);
            }
            Element lineSum = XmlHelper.appendEmptyNS(doc, lineSet, NS_RAM, "ram:SpecifiedTradeSettlementLineMonetarySummation");
            XmlHelper.appendNS(doc, lineSum, NS_RAM, "ram:LineTotalAmount", CodecUtils.formatAmount(item.lineExtensionAmount()));
        }

        // ApplicableHeaderTradeAgreement
        Element agr = XmlHelper.appendEmptyNS(doc, tx, NS_RAM, "ram:ApplicableHeaderTradeAgreement");
        XmlHelper.appendNS(doc, agr, NS_RAM, "ram:BuyerReference", invoice.buyerReference());
        writeParty(doc, agr, "ram:SellerTradeParty", invoice.seller());
        writeParty(doc, agr, "ram:BuyerTradeParty", invoice.buyer());
        if (invoice.orderReference() != null) {
            Element o = XmlHelper.appendEmptyNS(doc, agr, NS_RAM, "ram:BuyerOrderReferencedDocument");
            XmlHelper.appendNS(doc, o, NS_RAM, "ram:IssuerAssignedID", invoice.orderReference());
        }
        if (invoice.contractReference() != null) {
            Element c = XmlHelper.appendEmptyNS(doc, agr, NS_RAM, "ram:ContractReferencedDocument");
            XmlHelper.appendNS(doc, c, NS_RAM, "ram:IssuerAssignedID", invoice.contractReference());
        }

        // ApplicableHeaderTradeDelivery
        Element del = XmlHelper.appendEmptyNS(doc, tx, NS_RAM, "ram:ApplicableHeaderTradeDelivery");
        if (invoice.deliveryParty() != null) {
            writeParty(doc, del, "ram:ShipToTradeParty", invoice.deliveryParty());
        }
        if (invoice.despatchAdviceReference() != null) {
            Element d = XmlHelper.appendEmptyNS(doc, del, NS_RAM, "ram:DespatchAdviceReferencedDocument");
            XmlHelper.appendNS(doc, d, NS_RAM, "ram:IssuerAssignedID", invoice.despatchAdviceReference());
        }

        // ApplicableHeaderTradeSettlement
        Element set = XmlHelper.appendEmptyNS(doc, tx, NS_RAM, "ram:ApplicableHeaderTradeSettlement");
        if (invoice.paymentMeans() != null && invoice.paymentMeans().paymentReference() != null) {
            XmlHelper.appendNS(doc, set, NS_RAM, "ram:PaymentReference", invoice.paymentMeans().paymentReference());
        }
        XmlHelper.appendNS(doc, set, NS_RAM, "ram:InvoiceCurrencyCode", currency);

        if (invoice.paymentMeans() != null) {
            PaymentMeans pm = invoice.paymentMeans();
            Element pmEl = XmlHelper.appendEmptyNS(doc, set, NS_RAM, "ram:SpecifiedTradeSettlementPaymentMeans");
            XmlHelper.appendNS(doc, pmEl, NS_RAM, "ram:TypeCode",
                    CodecUtils.nonBlankOrDefault(pm.paymentMeansCode(), PaymentMeans.CODE_CREDIT_TRANSFER));
            if (pm.bankAccount() != null && pm.bankAccount().iban() != null) {
                Element acc = XmlHelper.appendEmptyNS(doc, pmEl, NS_RAM, "ram:PayeePartyCreditorFinancialAccount");
                XmlHelper.appendNS(doc, acc, NS_RAM, "ram:IBANID", pm.bankAccount().normalizedIban());
                XmlHelper.appendNS(doc, acc, NS_RAM, "ram:AccountName", pm.bankAccount().accountName());
                if (pm.bankAccount().bic() != null) {
                    Element inst = XmlHelper.appendEmptyNS(doc, pmEl, NS_RAM, "ram:PayeeSpecifiedCreditorFinancialInstitution");
                    XmlHelper.appendNS(doc, inst, NS_RAM, "ram:BICID", pm.bankAccount().bic());
                }
            }
        }

        List<TaxSubtotal> taxSubtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);
        for (int i = 0; i < taxSubtotals.size(); i++) {
            TaxSubtotal ts = taxSubtotals.get(i);
            Element taxEl = XmlHelper.appendEmptyNS(doc, set, NS_RAM, "ram:ApplicableTradeTax");
            XmlHelper.appendNS(doc, taxEl, NS_RAM, "ram:CalculatedAmount", CodecUtils.formatAmount(ts.taxAmount()));
            XmlHelper.appendNS(doc, taxEl, NS_RAM, "ram:TypeCode", "VAT");
            XmlHelper.appendNS(doc, taxEl, NS_RAM, "ram:ExemptionReason", ts.exemptionReason());
            XmlHelper.appendNS(doc, taxEl, NS_RAM, "ram:BasisAmount", CodecUtils.formatAmount(ts.taxableAmount()));
            XmlHelper.appendNS(doc, taxEl, NS_RAM, "ram:CategoryCode", CodecUtils.taxCategoryCodeOrDefault(ts, diagnostics, i));
            if (ts.ratePercent() != null) {
                XmlHelper.appendNS(doc, taxEl, NS_RAM, "ram:RateApplicablePercent", CodecUtils.formatRate(ts.ratePercent()));
            }
        }

        if (invoice.billingPeriod() != null) {
            Element bp = XmlHelper.appendEmptyNS(doc, set, NS_RAM, "ram:BillingSpecifiedPeriod");
            if (invoice.billingPeriod().startDate() != null) {
                appendDate102(doc, bp, NS_RAM, "ram:StartDateTime", invoice.billingPeriod().startDate());
            }
            if (invoice.billingPeriod().endDate() != null) {
                appendDate102(doc, bp, NS_RAM, "ram:EndDateTime", invoice.billingPeriod().endDate());
            }
        }

        for (AllowanceCharge ac : invoice.allowancesCharges()) {
            writeAllowanceCharge(doc, set, ac);
        }

        CodecUtils.warnIfPaymentTermsDiscountUnsupported(invoice, diagnostics, "ZUGFeRD/CII");
        LocalDate dueDate = CodecUtils.effectiveDueDate(invoice, issueDate);
        if (dueDate != null || (invoice.paymentTerms() != null && invoice.paymentTerms().description() != null)) {
            Element pt = XmlHelper.appendEmptyNS(doc, set, NS_RAM, "ram:SpecifiedTradePaymentTerms");
            if (invoice.paymentTerms() != null) {
                XmlHelper.appendNS(doc, pt, NS_RAM, "ram:Description", invoice.paymentTerms().description());
            }
            if (dueDate != null) {
                appendDate102(doc, pt, NS_RAM, "ram:DueDateDateTime", dueDate);
            }
        }

        BigDecimal net = CodecUtils.effectiveTaxExclusiveAmount(invoice);
        BigDecimal lineExt = CodecUtils.effectiveLineExtensionAmount(invoice);
        BigDecimal tax = CodecUtils.effectiveTaxTotalAmount(invoice);
        BigDecimal gross = CodecUtils.effectiveTaxInclusiveAmount(invoice);
        BigDecimal payable = CodecUtils.effectivePayableAmount(invoice);

        Element sum = XmlHelper.appendEmptyNS(doc, set, NS_RAM, "ram:SpecifiedTradeSettlementHeaderMonetarySummation");
        XmlHelper.appendNS(doc, sum, NS_RAM, "ram:LineTotalAmount", CodecUtils.formatAmount(lineExt));
        BigDecimal chargeTotal = CodecUtils.effectiveChargeTotalAmount(invoice);
        if (chargeTotal != null) {
            XmlHelper.appendNS(doc, sum, NS_RAM, "ram:ChargeTotalAmount", CodecUtils.formatAmount(chargeTotal));
        }
        BigDecimal allowanceTotal = CodecUtils.effectiveAllowanceTotalAmount(invoice);
        if (allowanceTotal != null) {
            XmlHelper.appendNS(doc, sum, NS_RAM, "ram:AllowanceTotalAmount", CodecUtils.formatAmount(allowanceTotal));
        }
        XmlHelper.appendNS(doc, sum, NS_RAM, "ram:TaxBasisTotalAmount", CodecUtils.formatAmount(net));
        Element tt = XmlHelper.appendNS(doc, sum, NS_RAM, "ram:TaxTotalAmount", CodecUtils.formatAmount(tax));
        if (tt != null) {
            tt.setAttribute("currencyID", currency);
        }
        XmlHelper.appendNS(doc, sum, NS_RAM, "ram:GrandTotalAmount", CodecUtils.formatAmount(gross));
        if (invoice.totals() != null && invoice.totals().prepaidAmount() != null) {
            XmlHelper.appendNS(doc, sum, NS_RAM, "ram:TotalPrepaidAmount", CodecUtils.formatAmount(invoice.totals().prepaidAmount()));
        }
        if (invoice.totals() != null && invoice.totals().roundingAmount() != null) {
            XmlHelper.appendNS(doc, sum, NS_RAM, "ram:RoundingAmount", CodecUtils.formatAmount(invoice.totals().roundingAmount()));
        }
        XmlHelper.appendNS(doc, sum, NS_RAM, "ram:DuePayableAmount", CodecUtils.formatAmount(payable));

        return new SerializeResult(XmlHelper.toPrettyXmlBytes(doc), "application/xml", "xml", diagnostics);
    }

    private AllowanceCharge parseAllowanceCharge(Element acEl, List<ConversionDiagnostic> diagnostics,
                                                 String taxCategoryFieldPath) {
        boolean charge = Boolean.parseBoolean(CodecUtils.nonBlankOrDefault(
                XmlHelper.text(acEl, "ChargeIndicator", "Indicator"), "false"));
        Element catTax = XmlHelper.firstChild(acEl, "CategoryTradeTax");
        return new AllowanceCharge(
                charge,
                XmlHelper.text(acEl, "Reason"),
                XmlHelper.text(acEl, "ReasonCode"),
                CodecUtils.parseDecimal(XmlHelper.text(acEl, "ActualAmount")),
                CodecUtils.parseDecimal(XmlHelper.text(acEl, "BasisAmount")),
                CodecUtils.parseDecimal(XmlHelper.text(acEl, "CalculationPercent")),
                CodecUtils.parseTaxCategory(XmlHelper.text(catTax, "CategoryCode"), diagnostics,
                        taxCategoryFieldPath),
                CodecUtils.parseDecimal(XmlHelper.text(catTax, "RateApplicablePercent"))
        );
    }

    private void writeAllowanceCharge(Document doc, Element parent, AllowanceCharge ac) {
        Element acEl = XmlHelper.appendEmptyNS(doc, parent, NS_RAM, "ram:SpecifiedTradeAllowanceCharge");
        Element ind = XmlHelper.appendEmptyNS(doc, acEl, NS_RAM, "ram:ChargeIndicator");
        XmlHelper.appendNS(doc, ind, NS_UDT, "udt:Indicator", String.valueOf(ac.chargeIndicator()));
        if (ac.multiplierPercent() != null) {
            XmlHelper.appendNS(doc, acEl, NS_RAM, "ram:CalculationPercent", CodecUtils.formatRate(ac.multiplierPercent()));
        }
        if (ac.baseAmount() != null) {
            XmlHelper.appendNS(doc, acEl, NS_RAM, "ram:BasisAmount", CodecUtils.formatAmount(ac.baseAmount()));
        }
        if (ac.amount() != null) {
            XmlHelper.appendNS(doc, acEl, NS_RAM, "ram:ActualAmount", CodecUtils.formatAmount(ac.amount()));
        }
        XmlHelper.appendNS(doc, acEl, NS_RAM, "ram:ReasonCode", ac.reasonCode());
        XmlHelper.appendNS(doc, acEl, NS_RAM, "ram:Reason", ac.reason());
        if (ac.taxCategory() != null) {
            Element ct = XmlHelper.appendEmptyNS(doc, acEl, NS_RAM, "ram:CategoryTradeTax");
            XmlHelper.appendNS(doc, ct, NS_RAM, "ram:TypeCode", "VAT");
            XmlHelper.appendNS(doc, ct, NS_RAM, "ram:CategoryCode", ac.taxCategory().code());
            if (ac.taxRatePercent() != null) {
                XmlHelper.appendNS(doc, ct, NS_RAM, "ram:RateApplicablePercent", CodecUtils.formatRate(ac.taxRatePercent()));
            }
        }
    }

    private Party parseParty(Element el) {
        if (el == null) {
            return null;
        }
        String partyId = XmlHelper.text(el, "ID");
        String name = XmlHelper.text(el, "Name");

        Element addrEl = XmlHelper.firstChild(el, "PostalTradeAddress");
        PostalAddress address = addrEl != null ? new PostalAddress(
                XmlHelper.text(addrEl, "LineOne"),
                null,
                XmlHelper.text(addrEl, "LineTwo"),
                XmlHelper.text(addrEl, "PostcodeCode"),
                XmlHelper.text(addrEl, "CityName"),
                XmlHelper.text(addrEl, "CountrySubDivisionName"),
                XmlHelper.text(addrEl, "CountryID")
        ) : null;

        Element uriEl = XmlHelper.path(el, "URIUniversalCommunication", "URIID");
        ElectronicAddress endpoint = uriEl != null
                ? new ElectronicAddress(XmlHelper.attr(uriEl, "schemeID"), XmlHelper.text(uriEl))
                : null;

        List<TaxRegistration> taxes = new ArrayList<>();
        for (Element trEl : XmlHelper.children(el, "SpecifiedTaxRegistration")) {
            Element idEl = XmlHelper.firstChild(trEl, "ID");
            if (idEl != null && XmlHelper.text(idEl) != null) {
                String scheme = CodecUtils.nonBlankOrDefault(XmlHelper.attr(idEl, "schemeID"), "VA");
                taxes.add(new TaxRegistration("VA".equalsIgnoreCase(scheme) ? "VAT" : scheme, XmlHelper.text(idEl)));
            }
        }

        Element contactEl = XmlHelper.firstChild(el, "DefinedTradeContact");
        Contact contact = contactEl != null ? new Contact(
                XmlHelper.text(contactEl, "PersonName"),
                XmlHelper.text(contactEl, "TelephoneUniversalCommunication", "CompleteNumber"),
                XmlHelper.text(contactEl, "EmailURIUniversalCommunication", "URIID")
        ) : null;

        return new Party(name, null, partyId, endpoint, taxes, address, contact);
    }

    private LineItem parseLineItem(Element li, List<ConversionDiagnostic> diagnostics, int index) {
        String id = XmlHelper.text(li, "AssociatedDocumentLineDocument", "LineID");
        Element prod = XmlHelper.firstChild(li, "SpecifiedTradeProduct");
        String name = XmlHelper.text(prod, "Name");
        String desc = XmlHelper.text(prod, "Description");
        String stdId = XmlHelper.text(prod, "GlobalID");
        String sellerId = XmlHelper.text(prod, "SellerAssignedID");
        String buyerId = XmlHelper.text(prod, "BuyerAssignedID");

        Element agr = XmlHelper.firstChild(li, "SpecifiedLineTradeAgreement");
        String orderLineRef = XmlHelper.text(agr, "BuyerOrderReferencedDocument", "LineID");
        Element priceEl = XmlHelper.firstChild(agr, "NetPriceProductTradePrice");
        BigDecimal unitPrice = CodecUtils.parseDecimal(XmlHelper.text(priceEl, "ChargeAmount"));
        BigDecimal baseQty = CodecUtils.parseDecimal(XmlHelper.text(priceEl, "BasisQuantity"));

        Element del = XmlHelper.firstChild(li, "SpecifiedLineTradeDelivery");
        Element qtyEl = XmlHelper.firstChild(del, "BilledQuantity");
        BigDecimal qty = CodecUtils.parseDecimal(XmlHelper.text(qtyEl));
        String unitCode = CodecUtils.nonBlankOrDefault(XmlHelper.attr(qtyEl, "unitCode"), "C62");

        Element set = XmlHelper.firstChild(li, "SpecifiedLineTradeSettlement");
        Element taxEl = XmlHelper.firstChild(set, "ApplicableTradeTax");
        TaxCategory cat = CodecUtils.parseTaxCategory(XmlHelper.text(taxEl, "CategoryCode"), diagnostics,
                "lineItems[" + index + "].taxCategory");
        BigDecimal rate = CodecUtils.parseDecimal(XmlHelper.text(taxEl, "RateApplicablePercent"));
        BigDecimal lineTotal = CodecUtils.parseDecimal(
                XmlHelper.text(set, "SpecifiedTradeSettlementLineMonetarySummation", "LineTotalAmount"));

        List<AllowanceCharge> lineAllowances = new ArrayList<>();
        int lineAllowanceIdx = 0;
        for (Element acEl : XmlHelper.children(set, "SpecifiedTradeAllowanceCharge")) {
            lineAllowances.add(parseAllowanceCharge(acEl, diagnostics,
                    "lineItems[" + index + "].allowancesCharges[" + lineAllowanceIdx++
                            + "].taxCategory"));
        }

        return new LineItem(id, name, desc, qty, unitCode, unitPrice, baseQty, lineTotal,
                sellerId, buyerId, stdId, cat, rate, lineAllowances, orderLineRef);
    }

    private void writeParty(Document doc, Element parent, String tagName, Party party) {
        Element p = XmlHelper.appendEmptyNS(doc, parent, NS_RAM, tagName);
        if (party == null) {
            return;
        }
        XmlHelper.appendNS(doc, p, NS_RAM, "ram:ID", party.partyId());
        XmlHelper.appendNS(doc, p, NS_RAM, "ram:Name", party.name());
        if (party.contact() != null && !party.contact().isEmpty()) {
            Element c = XmlHelper.appendEmptyNS(doc, p, NS_RAM, "ram:DefinedTradeContact");
            XmlHelper.appendNS(doc, c, NS_RAM, "ram:PersonName", party.contact().name());
            if (party.contact().phone() != null) {
                Element tel = XmlHelper.appendEmptyNS(doc, c, NS_RAM, "ram:TelephoneUniversalCommunication");
                XmlHelper.appendNS(doc, tel, NS_RAM, "ram:CompleteNumber", party.contact().phone());
            }
            if (party.contact().email() != null) {
                Element em = XmlHelper.appendEmptyNS(doc, c, NS_RAM, "ram:EmailURIUniversalCommunication");
                XmlHelper.appendNS(doc, em, NS_RAM, "ram:URIID", party.contact().email());
            }
        }
        if (party.address() != null && !party.address().isEmpty()) {
            PostalAddress a = party.address();
            Element addr = XmlHelper.appendEmptyNS(doc, p, NS_RAM, "ram:PostalTradeAddress");
            XmlHelper.appendNS(doc, addr, NS_RAM, "ram:PostcodeCode", a.postalCode());
            XmlHelper.appendNS(doc, addr, NS_RAM, "ram:LineOne", a.fullStreetLine());
            XmlHelper.appendNS(doc, addr, NS_RAM, "ram:LineTwo", a.additionalStreetName());
            XmlHelper.appendNS(doc, addr, NS_RAM, "ram:CityName", a.city());
            XmlHelper.appendNS(doc, addr, NS_RAM, "ram:CountryID", a.countryCode() != null ? a.countryCode().toUpperCase() : null);
            XmlHelper.appendNS(doc, addr, NS_RAM, "ram:CountrySubDivisionName", a.countrySubdivision());
        }
        if (party.electronicAddress() != null && party.electronicAddress().value() != null) {
            Element u = XmlHelper.appendEmptyNS(doc, p, NS_RAM, "ram:URIUniversalCommunication");
            Element uid = XmlHelper.appendNS(doc, u, NS_RAM, "ram:URIID", party.electronicAddress().value());
            if (uid != null && party.electronicAddress().scheme() != null) {
                uid.setAttribute("schemeID", party.electronicAddress().scheme());
            }
        }
        for (TaxRegistration tr : party.taxRegistrations()) {
            if (tr.id() == null || tr.id().isBlank()) {
                continue;
            }
            Element str = XmlHelper.appendEmptyNS(doc, p, NS_RAM, "ram:SpecifiedTaxRegistration");
            Element id = XmlHelper.appendNS(doc, str, NS_RAM, "ram:ID", tr.id());
            if (id != null) {
                id.setAttribute("schemeID", "VAT".equalsIgnoreCase(tr.scheme()) ? "VA" : CodecUtils.nonBlankOrDefault(tr.scheme(), "VA"));
            }
        }
    }

    private void appendDate102(Document doc, Element parent, String ns, String tagName, LocalDate date) {
        Element dt = XmlHelper.appendEmptyNS(doc, parent, ns, tagName);
        Element str = XmlHelper.appendNS(doc, dt, NS_UDT, "udt:DateTimeString", date.format(CodecUtils.BASIC_ISO_DATE));
        if (str != null) {
            str.setAttribute("format", "102");
        }
    }

    private static String inferRefType(String ref) {
        if (ref == null || ref.isBlank()) {
            return PaymentMeans.REF_TYPE_NON;
        }
        String norm = ref.replaceAll("\\s+", "");
        if (norm.matches("\\d{27}")) {
            return PaymentMeans.REF_TYPE_QRR;
        }
        if (norm.toUpperCase().startsWith("RF")) {
            return PaymentMeans.REF_TYPE_SCOR;
        }
        return PaymentMeans.REF_TYPE_NON;
    }
}
