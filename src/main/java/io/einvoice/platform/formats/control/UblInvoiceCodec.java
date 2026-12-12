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
 * OASIS UBL 2.1 Invoice & CreditNote codec (EN 16931 / Peppol BIS Billing 3.0 compatible).
 */
@ApplicationScoped
public class UblInvoiceCodec implements FormatCodec {

    public static final String NS_INVOICE = "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2";
    public static final String NS_CREDIT_NOTE = "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2";
    public static final String NS_CAC = "urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2";
    public static final String NS_CBC = "urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2";

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.UBL_21,
            "UBL 2.1 (Peppol BIS Billing 3.0)",
            "2.1",
            "OASIS Universal Business Language 2.1 Invoice & CreditNote aligned with EN 16931 and Peppol BIS 3.0.",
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
                    FormatCapability.TAX_POINT_DATE,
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
            return DetectionResult.noMatch(FormatId.UBL_21);
        }
        Element root = maybeDoc.get().getDocumentElement();
        String ns = root.getNamespaceURI();
        String local = XmlHelper.localName(root);

        if (NS_INVOICE.equals(ns) && "Invoice".equals(local)) {
            String ublVersion = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "UBLVersionID"), "2.1");
            return new DetectionResult(FormatId.UBL_21, DocumentType.INVOICE, 0.99, ublVersion,
                    "Matched UBL 2.x Invoice namespace and root element");
        }
        if (NS_CREDIT_NOTE.equals(ns) && "CreditNote".equals(local)) {
            String ublVersion = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "UBLVersionID"), "2.1");
            return new DetectionResult(FormatId.UBL_21, DocumentType.INVOICE, 0.99, ublVersion,
                    "Matched UBL 2.x CreditNote namespace and root element");
        }
        if (("Invoice".equals(local) || "CreditNote".equals(local))
                && XmlHelper.firstChild(root, "AccountingSupplierParty") != null) {
            return new DetectionResult(FormatId.UBL_21, DocumentType.INVOICE, 0.88, "2.1",
                    "Matched UBL structure via AccountingSupplierParty element");
        }
        return DetectionResult.noMatch(FormatId.UBL_21);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        Document doc = XmlHelper.parse(rawContent);
        Element root = doc.getDocumentElement();
        boolean isCreditNote = "CreditNote".equals(XmlHelper.localName(root));
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();

        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();
        builder.documentNumber(XmlHelper.text(root, "ID"));
        LocalDate issueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(root, "IssueDate"));
        builder.issueDate(issueDate);
        builder.dueDate(CodecUtils.parseFlexibleDate(XmlHelper.text(root, "DueDate")));
        builder.taxPointDate(CodecUtils.parseFlexibleDate(XmlHelper.text(root, "TaxPointDate")));

        String typeCodeStr = XmlHelper.text(root, isCreditNote ? "CreditNoteTypeCode" : "InvoiceTypeCode");
        // A CreditNote root already identifies the type; a missing/unknown code otherwise
        // defaults to 380 only with a warning (never silently).
        builder.typeCode(typeCodeStr != null ? CodecUtils.parseTypeCode(typeCodeStr, diagnostics)
                : (isCreditNote ? InvoiceTypeCode.CREDIT_NOTE
                        : CodecUtils.parseTypeCode(null, diagnostics)));

        String rawCurrency = XmlHelper.text(root, "DocumentCurrencyCode");
        CodecUtils.warnDefaultedIdentity(diagnostics, rawCurrency, "currencyCode", "\"CHF\"");
        builder.currencyCode(CodecUtils.nonBlankOrDefault(rawCurrency, "CHF"));
        builder.buyerReference(XmlHelper.text(root, "BuyerReference"));
        builder.orderReference(XmlHelper.text(root, "OrderReference", "ID"));
        builder.contractReference(XmlHelper.text(root, "ContractDocumentReference", "ID"));
        builder.despatchAdviceReference(XmlHelper.text(root, "DespatchDocumentReference", "ID"));

        for (Element noteEl : XmlHelper.children(root, "Note")) {
            builder.addNote(XmlHelper.text(noteEl));
        }

        Element periodEl = XmlHelper.firstChild(root, "InvoicePeriod");
        if (periodEl != null) {
            LocalDate start = CodecUtils.parseFlexibleDate(XmlHelper.text(periodEl, "StartDate"));
            LocalDate end = CodecUtils.parseFlexibleDate(XmlHelper.text(periodEl, "EndDate"));
            if (start != null || end != null) {
                builder.billingPeriod(new BillingPeriod(start, end));
            }
        }

        Element supplierWrapper = XmlHelper.firstChild(root, "AccountingSupplierParty");
        if (supplierWrapper != null) {
            builder.seller(parseParty(XmlHelper.firstChild(supplierWrapper, "Party")));
        }
        Element customerWrapper = XmlHelper.firstChild(root, "AccountingCustomerParty");
        if (customerWrapper != null) {
            builder.buyer(parseParty(XmlHelper.firstChild(customerWrapper, "Party")));
        }
        Element deliveryEl = XmlHelper.firstChild(root, "Delivery");
        if (deliveryEl != null) {
            Element delPartyEl = XmlHelper.firstChild(deliveryEl, "DeliveryParty");
            Element delLocEl = XmlHelper.firstChild(deliveryEl, "DeliveryLocation");
            String delName = delPartyEl != null ? XmlHelper.text(delPartyEl, "PartyName", "Name") : null;
            PostalAddress delAddr = delLocEl != null ? parseAddress(XmlHelper.firstChild(delLocEl, "Address")) : null;
            if (delName != null || (delAddr != null && !delAddr.isEmpty())) {
                builder.deliveryParty(new Party(delName, null, null, null, List.of(), delAddr, null));
            }
        }

        Element pmEl = XmlHelper.firstChild(root, "PaymentMeans");
        if (pmEl != null) {
            String code = XmlHelper.text(pmEl, "PaymentMeansCode");
            String paymentId = XmlHelper.text(pmEl, "PaymentID");
            Element accEl = XmlHelper.firstChild(pmEl, "PayeeFinancialAccount");
            BankAccount bankAccount = null;
            if (accEl != null) {
                String iban = XmlHelper.text(accEl, "ID");
                String accName = XmlHelper.text(accEl, "Name");
                String bic = XmlHelper.text(accEl, "FinancialInstitutionBranch", "ID");
                bankAccount = new BankAccount(iban, bic, accName, null);
            }
            String refType = inferReferenceType(paymentId);
            builder.paymentMeans(new PaymentMeans(code, paymentId, refType, bankAccount, null));
        }

        Element ptEl = XmlHelper.firstChild(root, "PaymentTerms");
        if (ptEl != null) {
            String ptNote = XmlHelper.text(ptEl, "Note");
            // PaymentDueDate inside PaymentTerms wins; fall back to the invoice-level DueDate.
            LocalDate dueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(ptEl, "PaymentDueDate"));
            if (dueDate == null) {
                dueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(root, "DueDate"));
            }
            BigDecimal discountPercent = CodecUtils.parseDecimal(XmlHelper.text(ptEl, "SettlementDiscountPercent"));
            Integer discountDays = null;
            Element settlementPeriod = XmlHelper.firstChild(ptEl, "SettlementPeriod");
            if (settlementPeriod != null) {
                LocalDate discountEnd = CodecUtils.parseFlexibleDate(XmlHelper.text(settlementPeriod, "EndDate"));
                if (discountEnd != null && issueDate != null && !discountEnd.isBefore(issueDate)) {
                    discountDays = (int) java.time.temporal.ChronoUnit.DAYS.between(issueDate, discountEnd);
                }
            }
            Integer netDays = CodecUtils.netDaysBetween(issueDate, dueDate);
            if (ptNote != null || dueDate != null || discountPercent != null || discountDays != null) {
                builder.paymentTerms(new PaymentTerms(ptNote, dueDate, netDays, discountPercent, discountDays));
            }
        }

        int allowanceIdx = 0;
        for (Element acEl : XmlHelper.children(root, "AllowanceCharge")) {
            builder.addAllowanceCharge(parseAllowanceCharge(acEl, diagnostics,
                    "allowancesCharges[" + allowanceIdx++ + "].taxCategory"));
        }

        BigDecimal taxTotalAmount = null;
        for (Element taxTotalEl : XmlHelper.children(root, "TaxTotal")) {
            BigDecimal tt = CodecUtils.parseDecimal(XmlHelper.text(taxTotalEl, "TaxAmount"));
            if (tt != null && taxTotalAmount == null) {
                taxTotalAmount = tt;
            }
            int subtotalIdx = 0;
            for (Element subEl : XmlHelper.children(taxTotalEl, "TaxSubtotal")) {
                BigDecimal taxable = CodecUtils.parseDecimal(XmlHelper.text(subEl, "TaxableAmount"));
                BigDecimal taxAmt = CodecUtils.parseDecimal(XmlHelper.text(subEl, "TaxAmount"));
                Element catEl = XmlHelper.firstChild(subEl, "TaxCategory");
                TaxCategory cat = CodecUtils.parseTaxCategory(XmlHelper.text(catEl, "ID"), diagnostics,
                        "taxSubtotals[" + subtotalIdx++ + "].category");
                BigDecimal rate = CodecUtils.parseDecimal(XmlHelper.text(catEl, "Percent"));
                String reason = XmlHelper.text(catEl, "TaxExemptionReason");
                builder.addTaxSubtotal(new TaxSubtotal(taxable, taxAmt, cat, rate, reason));
            }
        }

        Element lmtEl = XmlHelper.firstChild(root, "LegalMonetaryTotal");
        if (lmtEl != null) {
            builder.totals(new MonetaryTotals(
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "LineExtensionAmount")),
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "AllowanceTotalAmount")),
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "ChargeTotalAmount")),
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "TaxExclusiveAmount")),
                    taxTotalAmount,
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "TaxInclusiveAmount")),
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "PrepaidAmount")),
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "PayableRoundingAmount")),
                    CodecUtils.parseDecimal(XmlHelper.text(lmtEl, "PayableAmount"))
            ));
        }

        String lineTag = isCreditNote ? "CreditNoteLine" : "InvoiceLine";
        String qtyTag = isCreditNote ? "CreditedQuantity" : "InvoicedQuantity";
        int lineIdx = 0;
        for (Element lineEl : XmlHelper.children(root, lineTag)) {
            builder.addLineItem(parseLineItem(lineEl, qtyTag, diagnostics, lineIdx++));
        }

        String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "UBLVersionID"), "2.1");
        CanonicalInvoice parsed = builder.build();
        CodecUtils.warnOnMissingParsedValues(parsed, diagnostics);
        return new ParseResult<>(parsed, version, diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("UBL 2.1 codec currently supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnOnMissingValuesToSerialize(invoice, diagnostics, "CHF");
        boolean isCreditNote = invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE;
        String rootNs = isCreditNote ? NS_CREDIT_NOTE : NS_INVOICE;
        String rootTag = isCreditNote ? "CreditNote" : "Invoice";

        Document doc = XmlHelper.newDocument();
        Element root = doc.createElementNS(rootNs, rootTag);
        root.setAttribute("xmlns:cac", NS_CAC);
        root.setAttribute("xmlns:cbc", NS_CBC);
        doc.appendChild(root);

        String currency = CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "CHF");
        String docNum = CodecUtils.nonBlankOrDefault(invoice.documentNumber(), "INV-UNKNOWN");
        LocalDate issueDate = invoice.issueDate() != null ? invoice.issueDate() : LocalDate.now();

        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:UBLVersionID", "2.1");
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:CustomizationID",
                "urn:cen.eu:en16931:2017#compliant#urn:fdc:peppol.eu:2017:poacc:billing:3.0");
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:ProfileID", "urn:fdc:peppol.eu:2017:poacc:billing:01:1.0");
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:ID", docNum);
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:IssueDate", issueDate.format(CodecUtils.ISO_DATE));
        if (invoice.dueDate() != null && !isCreditNote) {
            XmlHelper.appendNS(doc, root, NS_CBC, "cbc:DueDate", invoice.dueDate().format(CodecUtils.ISO_DATE));
        }
        XmlHelper.appendNS(doc, root, NS_CBC,
                isCreditNote ? "cbc:CreditNoteTypeCode" : "cbc:InvoiceTypeCode",
                invoice.typeCode().unCode());
        for (String note : invoice.notes()) {
            XmlHelper.appendNS(doc, root, NS_CBC, "cbc:Note", note);
        }
        if (invoice.taxPointDate() != null) {
            XmlHelper.appendNS(doc, root, NS_CBC, "cbc:TaxPointDate", invoice.taxPointDate().format(CodecUtils.ISO_DATE));
        }
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:DocumentCurrencyCode", currency);
        if (invoice.buyerReference() != null) {
            XmlHelper.appendNS(doc, root, NS_CBC, "cbc:BuyerReference", invoice.buyerReference());
        }

        if (invoice.billingPeriod() != null) {
            Element periodEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:InvoicePeriod");
            if (invoice.billingPeriod().startDate() != null) {
                XmlHelper.appendNS(doc, periodEl, NS_CBC, "cbc:StartDate", invoice.billingPeriod().startDate().format(CodecUtils.ISO_DATE));
            }
            if (invoice.billingPeriod().endDate() != null) {
                XmlHelper.appendNS(doc, periodEl, NS_CBC, "cbc:EndDate", invoice.billingPeriod().endDate().format(CodecUtils.ISO_DATE));
            }
        }
        if (invoice.orderReference() != null) {
            Element orderRef = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:OrderReference");
            XmlHelper.appendNS(doc, orderRef, NS_CBC, "cbc:ID", invoice.orderReference());
        }
        if (invoice.despatchAdviceReference() != null) {
            Element ref = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:DespatchDocumentReference");
            XmlHelper.appendNS(doc, ref, NS_CBC, "cbc:ID", invoice.despatchAdviceReference());
        }
        if (invoice.contractReference() != null) {
            Element ref = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:ContractDocumentReference");
            XmlHelper.appendNS(doc, ref, NS_CBC, "cbc:ID", invoice.contractReference());
        }

        Element supWrap = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:AccountingSupplierParty");
        writeParty(doc, supWrap, invoice.seller());

        Element custWrap = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:AccountingCustomerParty");
        writeParty(doc, custWrap, invoice.buyer());

        if (invoice.deliveryParty() != null) {
            Element delEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:Delivery");
            if (invoice.deliveryParty().address() != null && !invoice.deliveryParty().address().isEmpty()) {
                Element locEl = XmlHelper.appendEmptyNS(doc, delEl, NS_CAC, "cac:DeliveryLocation");
                writeAddress(doc, locEl, "cac:Address", invoice.deliveryParty().address());
            }
            if (invoice.deliveryParty().name() != null) {
                Element dpEl = XmlHelper.appendEmptyNS(doc, delEl, NS_CAC, "cac:DeliveryParty");
                Element pnEl = XmlHelper.appendEmptyNS(doc, dpEl, NS_CAC, "cac:PartyName");
                XmlHelper.appendNS(doc, pnEl, NS_CBC, "cbc:Name", invoice.deliveryParty().name());
            }
        }

        if (invoice.paymentMeans() != null) {
            PaymentMeans pm = invoice.paymentMeans();
            Element pmEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:PaymentMeans");
            XmlHelper.appendNS(doc, pmEl, NS_CBC, "cbc:PaymentMeansCode",
                    CodecUtils.nonBlankOrDefault(pm.paymentMeansCode(), PaymentMeans.CODE_CREDIT_TRANSFER));
            if (pm.paymentReference() != null) {
                XmlHelper.appendNS(doc, pmEl, NS_CBC, "cbc:PaymentID", pm.paymentReference());
            }
            if (pm.bankAccount() != null && pm.bankAccount().iban() != null) {
                Element accEl = XmlHelper.appendEmptyNS(doc, pmEl, NS_CAC, "cac:PayeeFinancialAccount");
                XmlHelper.appendNS(doc, accEl, NS_CBC, "cbc:ID", pm.bankAccount().normalizedIban());
                if (pm.bankAccount().accountName() != null) {
                    XmlHelper.appendNS(doc, accEl, NS_CBC, "cbc:Name", pm.bankAccount().accountName());
                }
                if (pm.bankAccount().bic() != null) {
                    Element branch = XmlHelper.appendEmptyNS(doc, accEl, NS_CAC, "cac:FinancialInstitutionBranch");
                    XmlHelper.appendNS(doc, branch, NS_CBC, "cbc:ID", pm.bankAccount().bic());
                }
            }
        }

        if (invoice.paymentTerms() != null) {
            PaymentTerms terms = invoice.paymentTerms();
            // UBL has no explicit net-days field; the due date carries it, so when only
            // netDays is known, derive the due date from the issue date (it round-trips
            // back into netDays on parse).
            LocalDate termsDueDate = terms.dueDate();
            if (termsDueDate == null && terms.netDays() != null) {
                termsDueDate = issueDate.plusDays(terms.netDays());
            }
            if (terms.description() != null || termsDueDate != null
                    || terms.discountPercent() != null || terms.discountDays() != null) {
                Element ptEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:PaymentTerms");
                XmlHelper.appendNS(doc, ptEl, NS_CBC, "cbc:Note", terms.description());
                if (termsDueDate != null) {
                    XmlHelper.appendNS(doc, ptEl, NS_CBC, "cbc:PaymentDueDate",
                            termsDueDate.format(CodecUtils.ISO_DATE));
                }
                if (terms.discountPercent() != null) {
                    XmlHelper.appendNS(doc, ptEl, NS_CBC, "cbc:SettlementDiscountPercent",
                            CodecUtils.formatRate(terms.discountPercent()));
                }
                if (terms.discountDays() != null) {
                    Element periodEl = XmlHelper.appendEmptyNS(doc, ptEl, NS_CAC, "cac:SettlementPeriod");
                    XmlHelper.appendNS(doc, periodEl, NS_CBC, "cbc:StartDate",
                            issueDate.format(CodecUtils.ISO_DATE));
                    XmlHelper.appendNS(doc, periodEl, NS_CBC, "cbc:EndDate",
                            issueDate.plusDays(terms.discountDays()).format(CodecUtils.ISO_DATE));
                }
            }
        }

        for (AllowanceCharge ac : invoice.allowancesCharges()) {
            writeAllowanceCharge(doc, root, ac, currency);
        }

        List<TaxSubtotal> taxSubtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);
        BigDecimal taxTotal = CodecUtils.effectiveTaxTotalAmount(invoice);
        Element taxTotalEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:TaxTotal");
        appendCurrencyAmount(doc, taxTotalEl, "cbc:TaxAmount", taxTotal, currency);
        for (int i = 0; i < taxSubtotals.size(); i++) {
            TaxSubtotal ts = taxSubtotals.get(i);
            Element subEl = XmlHelper.appendEmptyNS(doc, taxTotalEl, NS_CAC, "cac:TaxSubtotal");
            appendCurrencyAmount(doc, subEl, "cbc:TaxableAmount", ts.taxableAmount(), currency);
            appendCurrencyAmount(doc, subEl, "cbc:TaxAmount", ts.taxAmount(), currency);
            Element catEl = XmlHelper.appendEmptyNS(doc, subEl, NS_CAC, "cac:TaxCategory");
            XmlHelper.appendNS(doc, catEl, NS_CBC, "cbc:ID", CodecUtils.taxCategoryCodeOrDefault(ts, diagnostics, i));
            if (ts.ratePercent() != null) {
                XmlHelper.appendNS(doc, catEl, NS_CBC, "cbc:Percent", CodecUtils.formatRate(ts.ratePercent()));
            }
            if (ts.exemptionReason() != null) {
                XmlHelper.appendNS(doc, catEl, NS_CBC, "cbc:TaxExemptionReason", ts.exemptionReason());
            }
            Element schemeEl = XmlHelper.appendEmptyNS(doc, catEl, NS_CAC, "cac:TaxScheme");
            XmlHelper.appendNS(doc, schemeEl, NS_CBC, "cbc:ID", "VAT");
        }

        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, diagnostics);
        BigDecimal net = CodecUtils.effectiveTaxExclusiveAmount(invoice);
        BigDecimal lineExt = CodecUtils.effectiveLineExtensionAmount(invoice);
        BigDecimal gross = CodecUtils.effectiveTaxInclusiveAmount(invoice);
        BigDecimal payable = CodecUtils.effectivePayableAmount(invoice);

        Element lmtEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:LegalMonetaryTotal");
        appendCurrencyAmount(doc, lmtEl, "cbc:LineExtensionAmount", lineExt, currency);
        appendCurrencyAmount(doc, lmtEl, "cbc:TaxExclusiveAmount", net, currency);
        appendCurrencyAmount(doc, lmtEl, "cbc:TaxInclusiveAmount", gross, currency);
        BigDecimal allowanceTotal = CodecUtils.effectiveAllowanceTotalAmount(invoice);
        if (allowanceTotal != null) {
            appendCurrencyAmount(doc, lmtEl, "cbc:AllowanceTotalAmount", allowanceTotal, currency);
        }
        BigDecimal chargeTotal = CodecUtils.effectiveChargeTotalAmount(invoice);
        if (chargeTotal != null) {
            appendCurrencyAmount(doc, lmtEl, "cbc:ChargeTotalAmount", chargeTotal, currency);
        }
        if (invoice.totals() != null && invoice.totals().prepaidAmount() != null) {
            appendCurrencyAmount(doc, lmtEl, "cbc:PrepaidAmount", invoice.totals().prepaidAmount(), currency);
        }
        if (invoice.totals() != null && invoice.totals().roundingAmount() != null) {
            appendCurrencyAmount(doc, lmtEl, "cbc:PayableRoundingAmount", invoice.totals().roundingAmount(), currency);
        }
        appendCurrencyAmount(doc, lmtEl, "cbc:PayableAmount", payable, currency);

        String lineTag = isCreditNote ? "cac:CreditNoteLine" : "cac:InvoiceLine";
        String qtyTag = isCreditNote ? "cbc:CreditedQuantity" : "cbc:InvoicedQuantity";
        int idx = 1;
        for (int i = 0; i < lines.size(); i++) {
            LineItem item = lines.get(i);
            Element lineEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, lineTag);
            XmlHelper.appendNS(doc, lineEl, NS_CBC, "cbc:ID", CodecUtils.nonBlankOrDefault(item.id(), String.valueOf(idx++)));
            Element qtyEl = XmlHelper.appendNS(doc, lineEl, NS_CBC, qtyTag, CodecUtils.formatQuantity(item.quantity()));
            if (qtyEl != null) {
                qtyEl.setAttribute("unitCode", item.unitCode());
            }
            appendCurrencyAmount(doc, lineEl, "cbc:LineExtensionAmount", item.lineExtensionAmount(), currency);
            if (item.orderLineReference() != null) {
                Element olr = XmlHelper.appendEmptyNS(doc, lineEl, NS_CAC, "cac:OrderLineReference");
                XmlHelper.appendNS(doc, olr, NS_CBC, "cbc:LineID", item.orderLineReference());
            }
            for (AllowanceCharge ac : item.allowancesCharges()) {
                writeAllowanceCharge(doc, lineEl, ac, currency);
            }
            Element itemEl = XmlHelper.appendEmptyNS(doc, lineEl, NS_CAC, "cac:Item");
            if (item.description() != null) {
                XmlHelper.appendNS(doc, itemEl, NS_CBC, "cbc:Description", item.description());
            }
            XmlHelper.appendNS(doc, itemEl, NS_CBC, "cbc:Name", CodecUtils.nonBlankOrDefault(item.name(), "Item"));
            if (item.buyerItemId() != null) {
                Element bid = XmlHelper.appendEmptyNS(doc, itemEl, NS_CAC, "cac:BuyersItemIdentification");
                XmlHelper.appendNS(doc, bid, NS_CBC, "cbc:ID", item.buyerItemId());
            }
            if (item.sellerItemId() != null) {
                Element sid = XmlHelper.appendEmptyNS(doc, itemEl, NS_CAC, "cac:SellersItemIdentification");
                XmlHelper.appendNS(doc, sid, NS_CBC, "cbc:ID", item.sellerItemId());
            }
            if (item.standardItemId() != null) {
                // The canonical model carries no scheme for the standard item id,
                // so schemeID 0160 (GTIN) is assumed here; warn instead of inventing silently.
                diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                        "lineItems[" + i + "].standardItemId",
                        "lineItems[" + i + "].standardItemId has no scheme in the canonical model; "
                                + "schemeID will be defaulted to \"0160\" (GTIN)."));
                Element std = XmlHelper.appendEmptyNS(doc, itemEl, NS_CAC, "cac:StandardItemIdentification");
                Element idEl = XmlHelper.appendNS(doc, std, NS_CBC, "cbc:ID", item.standardItemId());
                if (idEl != null) {
                    idEl.setAttribute("schemeID", "0160");
                }
            }
            Element taxCat = XmlHelper.appendEmptyNS(doc, itemEl, NS_CAC, "cac:ClassifiedTaxCategory");
            XmlHelper.appendNS(doc, taxCat, NS_CBC, "cbc:ID", item.taxCategory().code());
            if (item.taxRatePercent() != null) {
                XmlHelper.appendNS(doc, taxCat, NS_CBC, "cbc:Percent", CodecUtils.formatRate(item.taxRatePercent()));
            }
            Element tsEl = XmlHelper.appendEmptyNS(doc, taxCat, NS_CAC, "cac:TaxScheme");
            XmlHelper.appendNS(doc, tsEl, NS_CBC, "cbc:ID", "VAT");

            Element priceEl = XmlHelper.appendEmptyNS(doc, lineEl, NS_CAC, "cac:Price");
            appendCurrencyAmount(doc, priceEl, "cbc:PriceAmount", item.unitPrice() != null ? item.unitPrice() : item.lineExtensionAmount(), currency);
            if (item.priceBaseQuantity() != null) {
                Element bq = XmlHelper.appendNS(doc, priceEl, NS_CBC, "cbc:BaseQuantity", CodecUtils.formatQuantity(item.priceBaseQuantity()));
                if (bq != null) {
                    bq.setAttribute("unitCode", item.unitCode());
                }
            }
        }

        return new SerializeResult(XmlHelper.toPrettyXmlBytes(doc), "application/xml", "xml", diagnostics);
    }

    private Party parseParty(Element partyEl) {
        if (partyEl == null) {
            return null;
        }
        Element endpointEl = XmlHelper.firstChild(partyEl, "EndpointID");
        ElectronicAddress endpoint = endpointEl != null
                ? new ElectronicAddress(XmlHelper.attr(endpointEl, "schemeID"), XmlHelper.text(endpointEl))
                : null;
        String partyId = XmlHelper.text(partyEl, "PartyIdentification", "ID");
        String tradingName = XmlHelper.text(partyEl, "PartyName", "Name");
        String legalName = XmlHelper.text(partyEl, "PartyLegalEntity", "RegistrationName");
        String name = legalName != null ? legalName : tradingName;

        List<TaxRegistration> taxes = new ArrayList<>();
        for (Element pts : XmlHelper.children(partyEl, "PartyTaxScheme")) {
            String companyId = XmlHelper.text(pts, "CompanyID");
            String scheme = CodecUtils.nonBlankOrDefault(XmlHelper.text(pts, "TaxScheme", "ID"), "VAT");
            if (companyId != null) {
                taxes.add(new TaxRegistration(scheme, companyId));
            }
        }

        PostalAddress addr = parseAddress(XmlHelper.firstChild(partyEl, "PostalAddress"));
        Element contactEl = XmlHelper.firstChild(partyEl, "Contact");
        Contact contact = contactEl != null
                ? new Contact(XmlHelper.text(contactEl, "Name"), XmlHelper.text(contactEl, "Telephone"), XmlHelper.text(contactEl, "ElectronicMail"))
                : null;

        return new Party(name, tradingName, partyId, endpoint, taxes, addr, contact);
    }

    private PostalAddress parseAddress(Element addrEl) {
        if (addrEl == null) {
            return null;
        }
        return new PostalAddress(
                XmlHelper.text(addrEl, "StreetName"),
                XmlHelper.text(addrEl, "BuildingNumber"),
                XmlHelper.text(addrEl, "AdditionalStreetName"),
                XmlHelper.text(addrEl, "PostalZone"),
                XmlHelper.text(addrEl, "CityName"),
                XmlHelper.text(addrEl, "CountrySubentity"),
                XmlHelper.text(addrEl, "Country", "IdentificationCode")
        );
    }

    private AllowanceCharge parseAllowanceCharge(Element el, List<ConversionDiagnostic> diagnostics,
                                                 String taxCategoryFieldPath) {
        boolean charge = Boolean.parseBoolean(CodecUtils.nonBlankOrDefault(XmlHelper.text(el, "ChargeIndicator"), "false"));
        Element taxCatEl = XmlHelper.firstChild(el, "TaxCategory");
        return new AllowanceCharge(
                charge,
                XmlHelper.text(el, "AllowanceChargeReason"),
                XmlHelper.text(el, "AllowanceChargeReasonCode"),
                CodecUtils.parseDecimal(XmlHelper.text(el, "Amount")),
                CodecUtils.parseDecimal(XmlHelper.text(el, "BaseAmount")),
                CodecUtils.parseDecimal(XmlHelper.text(el, "MultiplierFactorNumeric")),
                CodecUtils.parseTaxCategory(XmlHelper.text(taxCatEl, "ID"), diagnostics,
                        taxCategoryFieldPath),
                CodecUtils.parseDecimal(XmlHelper.text(taxCatEl, "Percent"))
        );
    }

    private LineItem parseLineItem(Element lineEl, String qtyTag, List<ConversionDiagnostic> diagnostics, int index) {
        String id = XmlHelper.text(lineEl, "ID");
        Element qtyEl = XmlHelper.firstChild(lineEl, qtyTag);
        BigDecimal qty = CodecUtils.parseDecimal(XmlHelper.text(qtyEl));
        String unitCode = CodecUtils.nonBlankOrDefault(XmlHelper.attr(qtyEl, "unitCode"), "C62");
        BigDecimal lineExt = CodecUtils.parseDecimal(XmlHelper.text(lineEl, "LineExtensionAmount"));
        String orderLineRef = XmlHelper.text(lineEl, "OrderLineReference", "LineID");

        Element itemEl = XmlHelper.firstChild(lineEl, "Item");
        String name = XmlHelper.text(itemEl, "Name");
        String desc = XmlHelper.text(itemEl, "Description");
        String buyerId = XmlHelper.text(itemEl, "BuyersItemIdentification", "ID");
        String sellerId = XmlHelper.text(itemEl, "SellersItemIdentification", "ID");
        String stdId = XmlHelper.text(itemEl, "StandardItemIdentification", "ID");
        Element taxCatEl = XmlHelper.firstChild(itemEl, "ClassifiedTaxCategory");
        TaxCategory taxCat = CodecUtils.parseTaxCategory(XmlHelper.text(taxCatEl, "ID"), diagnostics,
                "lineItems[" + index + "].taxCategory");
        BigDecimal taxRate = CodecUtils.parseDecimal(XmlHelper.text(taxCatEl, "Percent"));

        Element priceEl = XmlHelper.firstChild(lineEl, "Price");
        BigDecimal unitPrice = CodecUtils.parseDecimal(XmlHelper.text(priceEl, "PriceAmount"));
        BigDecimal baseQty = CodecUtils.parseDecimal(XmlHelper.text(priceEl, "BaseQuantity"));

        List<AllowanceCharge> lineAllowances = new ArrayList<>();
        int lineAllowanceIdx = 0;
        for (Element acEl : XmlHelper.children(lineEl, "AllowanceCharge")) {
            lineAllowances.add(parseAllowanceCharge(acEl, diagnostics,
                    "lineItems[" + index + "].allowancesCharges[" + lineAllowanceIdx++
                            + "].taxCategory"));
        }

        return new LineItem(id, name, desc, qty, unitCode, unitPrice, baseQty, lineExt,
                sellerId, buyerId, stdId, taxCat, taxRate, lineAllowances, orderLineRef);
    }

    private void writeParty(Document doc, Element wrapper, Party party) {
        Element partyEl = XmlHelper.appendEmptyNS(doc, wrapper, NS_CAC, "cac:Party");
        if (party == null) {
            return;
        }
        if (party.electronicAddress() != null && party.electronicAddress().value() != null) {
            Element ep = XmlHelper.appendNS(doc, partyEl, NS_CBC, "cbc:EndpointID", party.electronicAddress().value());
            if (ep != null && party.electronicAddress().scheme() != null) {
                ep.setAttribute("schemeID", party.electronicAddress().scheme());
            }
        }
        if (party.partyId() != null) {
            Element pi = XmlHelper.appendEmptyNS(doc, partyEl, NS_CAC, "cac:PartyIdentification");
            XmlHelper.appendNS(doc, pi, NS_CBC, "cbc:ID", party.partyId());
        }
        if (party.tradingName() != null || party.name() != null) {
            Element pn = XmlHelper.appendEmptyNS(doc, partyEl, NS_CAC, "cac:PartyName");
            XmlHelper.appendNS(doc, pn, NS_CBC, "cbc:Name", CodecUtils.nonBlankOrDefault(party.tradingName(), party.name()));
        }
        if (party.address() != null && !party.address().isEmpty()) {
            writeAddress(doc, partyEl, "cac:PostalAddress", party.address());
        }
        for (TaxRegistration tr : party.taxRegistrations()) {
            if (tr.id() == null || tr.id().isBlank()) {
                continue;
            }
            Element pts = XmlHelper.appendEmptyNS(doc, partyEl, NS_CAC, "cac:PartyTaxScheme");
            XmlHelper.appendNS(doc, pts, NS_CBC, "cbc:CompanyID", tr.id());
            Element ts = XmlHelper.appendEmptyNS(doc, pts, NS_CAC, "cac:TaxScheme");
            XmlHelper.appendNS(doc, ts, NS_CBC, "cbc:ID", CodecUtils.nonBlankOrDefault(tr.scheme(), "VAT"));
        }
        if (party.name() != null) {
            Element ple = XmlHelper.appendEmptyNS(doc, partyEl, NS_CAC, "cac:PartyLegalEntity");
            XmlHelper.appendNS(doc, ple, NS_CBC, "cbc:RegistrationName", party.name());
        }
        if (party.contact() != null && !party.contact().isEmpty()) {
            Element c = XmlHelper.appendEmptyNS(doc, partyEl, NS_CAC, "cac:Contact");
            XmlHelper.appendNS(doc, c, NS_CBC, "cbc:Name", party.contact().name());
            XmlHelper.appendNS(doc, c, NS_CBC, "cbc:Telephone", party.contact().phone());
            XmlHelper.appendNS(doc, c, NS_CBC, "cbc:ElectronicMail", party.contact().email());
        }
    }

    private void writeAddress(Document doc, Element parent, String tagName, PostalAddress addr) {
        Element el = XmlHelper.appendEmptyNS(doc, parent, NS_CAC, tagName);
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:StreetName", addr.fullStreetLine());
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:AdditionalStreetName", addr.additionalStreetName());
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:CityName", addr.city());
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:PostalZone", addr.postalCode());
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:CountrySubentity", addr.countrySubdivision());
        if (addr.countryCode() != null) {
            Element c = XmlHelper.appendEmptyNS(doc, el, NS_CAC, "cac:Country");
            XmlHelper.appendNS(doc, c, NS_CBC, "cbc:IdentificationCode", addr.countryCode().toUpperCase());
        }
    }

    private void writeAllowanceCharge(Document doc, Element parent, AllowanceCharge ac, String currency) {
        Element el = XmlHelper.appendEmptyNS(doc, parent, NS_CAC, "cac:AllowanceCharge");
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:ChargeIndicator", String.valueOf(ac.chargeIndicator()));
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:AllowanceChargeReasonCode", ac.reasonCode());
        XmlHelper.appendNS(doc, el, NS_CBC, "cbc:AllowanceChargeReason", ac.reason());
        if (ac.multiplierPercent() != null) {
            XmlHelper.appendNS(doc, el, NS_CBC, "cbc:MultiplierFactorNumeric", CodecUtils.formatRate(ac.multiplierPercent()));
        }
        if (ac.amount() != null) {
            appendCurrencyAmount(doc, el, "cbc:Amount", ac.amount(), currency);
        }
        if (ac.baseAmount() != null) {
            appendCurrencyAmount(doc, el, "cbc:BaseAmount", ac.baseAmount(), currency);
        }
        if (ac.taxCategory() != null) {
            Element tc = XmlHelper.appendEmptyNS(doc, el, NS_CAC, "cac:TaxCategory");
            XmlHelper.appendNS(doc, tc, NS_CBC, "cbc:ID", ac.taxCategory().code());
            if (ac.taxRatePercent() != null) {
                XmlHelper.appendNS(doc, tc, NS_CBC, "cbc:Percent", CodecUtils.formatRate(ac.taxRatePercent()));
            }
            Element ts = XmlHelper.appendEmptyNS(doc, tc, NS_CAC, "cac:TaxScheme");
            XmlHelper.appendNS(doc, ts, NS_CBC, "cbc:ID", "VAT");
        }
    }

    private void appendCurrencyAmount(Document doc, Element parent, String qName, BigDecimal amount, String currency) {
        Element el = XmlHelper.appendNS(doc, parent, NS_CBC, qName, CodecUtils.formatAmount(amount));
        if (el != null) {
            el.setAttribute("currencyID", currency);
        }
    }

    private static String inferReferenceType(String paymentId) {
        if (paymentId == null || paymentId.isBlank()) {
            return PaymentMeans.REF_TYPE_NON;
        }
        String norm = paymentId.replaceAll("\\s+", "");
        if (norm.matches("\\d{27}")) {
            return PaymentMeans.REF_TYPE_QRR;
        }
        if (norm.toUpperCase().startsWith("RF")) {
            return PaymentMeans.REF_TYPE_SCOR;
        }
        return PaymentMeans.REF_TYPE_NON;
    }
}
