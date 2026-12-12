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
 * Swiss PostFinance Yellowbill 3.0 (ybInvoice 3.0.x) XML codec.
 * Root hierarchy: /Envelope/Body/Invoice with structured swissDIGIN/EN 16931 extensions.
 */
@ApplicationScoped
public class Yellowbill3Codec implements FormatCodec {

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.YELLOWBILL_3,
            "PostFinance Yellowbill 3 (ybInvoice 3.0)",
            "3.0.1",
            "Swiss PostFinance Yellowbill 3.0 eBill / swissDIGIN B2B XML format (/Envelope/Body/Invoice).",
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
                    FormatCapability.BANK_ACCOUNT,
                    FormatCapability.QR_REFERENCE,
                    FormatCapability.BILLING_PERIOD,
                    FormatCapability.ORDER_REFERENCE,
                    FormatCapability.BUYER_REFERENCE,
                    FormatCapability.DELIVERY_PARTY,
                    FormatCapability.CREDIT_NOTE,
                    FormatCapability.ELECTRONIC_ADDRESS,
                    FormatCapability.NOTES,
                    FormatCapability.CONTRACT_REFERENCE,
                    FormatCapability.PARTY_CONTACT,
                    FormatCapability.PARTY_TAX_REGISTRATION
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
            return DetectionResult.noMatch(FormatId.YELLOWBILL_3);
        }
        Element root = maybeDoc.get().getDocumentElement();
        if (!"Envelope".equals(XmlHelper.localName(root))) {
            return DetectionResult.noMatch(FormatId.YELLOWBILL_3);
        }
        Element invoice = XmlHelper.path(root, "Body", "Invoice");
        if (invoice != null) {
            String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "Header", "Version"), "3.0");
            double conf = version.startsWith("3") || XmlHelper.path(invoice, "Header", "SenderParty") != null ? 0.99 : 0.95;
            return new DetectionResult(FormatId.YELLOWBILL_3, DocumentType.INVOICE, conf, version,
                    "Matched Yellowbill 3 XML structure (/Envelope/Body/Invoice)");
        }
        return DetectionResult.noMatch(FormatId.YELLOWBILL_3);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        Document doc = XmlHelper.parse(rawContent);
        Element root = doc.getDocumentElement();
        Element inv = XmlHelper.path(root, "Body", "Invoice");
        if (inv == null) {
            throw new IllegalArgumentException("Missing /Envelope/Body/Invoice element in Yellowbill 3 document");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();

        Element header = XmlHelper.firstChild(inv, "Header");
        if (header != null) {
            String docType = XmlHelper.text(header, "DocumentType");
            builder.typeCode(CodecUtils.parseTypeCode(docType, diagnostics));
            builder.documentNumber(XmlHelper.text(header, "DocumentID"));
            LocalDate issueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(header, "DocumentDate"));
            builder.issueDate(issueDate);
            String rawCurrency = XmlHelper.text(header, "Currency");
            CodecUtils.warnDefaultedIdentity(diagnostics, rawCurrency, "currencyCode", "\"CHF\"");
            builder.currencyCode(CodecUtils.nonBlankOrDefault(rawCurrency, "CHF"));
            builder.buyerReference(XmlHelper.text(header, "BuyerReference"));
            builder.orderReference(XmlHelper.text(header, "OrderReference"));
            builder.contractReference(XmlHelper.text(header, "ContractReference"));

            Element bpEl = XmlHelper.firstChild(header, "BillingPeriod");
            if (bpEl != null) {
                LocalDate start = CodecUtils.parseFlexibleDate(XmlHelper.text(bpEl, "StartDate"));
                LocalDate end = CodecUtils.parseFlexibleDate(XmlHelper.text(bpEl, "EndDate"));
                if (start != null || end != null) {
                    builder.billingPeriod(new BillingPeriod(start, end));
                }
            }

            builder.seller(parseParty(XmlHelper.firstChild(header, "SenderParty")));
            builder.buyer(parseParty(XmlHelper.firstChild(header, "RecipientParty")));
            for (Element other : XmlHelper.children(header, "OtherParty")) {
                if ("DP".equalsIgnoreCase(XmlHelper.attr(other, "Type"))
                        || "ST".equalsIgnoreCase(XmlHelper.attr(other, "Type"))) {
                    builder.deliveryParty(parseParty(other));
                }
            }

            Element ptEl = XmlHelper.firstChild(header, "PaymentTerms");
            if (ptEl != null) {
                Element sp = XmlHelper.firstChild(ptEl, "SinglePayment");
                LocalDate due = CodecUtils.parseFlexibleDate(XmlHelper.text(sp != null ? sp : ptEl, "DueDate"));
                builder.dueDate(due);
                String desc = XmlHelper.text(ptEl, "Description");
                if (desc != null || due != null) {
                    builder.paymentTerms(new PaymentTerms(desc, due,
                            CodecUtils.netDaysBetween(issueDate, due), null, null));
                }
                Element paymentSrc = sp != null ? sp : ptEl;
                String iban = XmlHelper.text(paymentSrc, "IBAN");
                String bic = XmlHelper.text(paymentSrc, "BIC");
                String refNo = XmlHelper.text(paymentSrc, "ReferenceNumber");
                String refType = XmlHelper.text(paymentSrc, "ReferenceType");
                if (refType == null && refNo != null) {
                    refType = SwissQrReferenceUtils.inferReferenceType(refNo);
                }
                if (iban != null || refNo != null) {
                    BankAccount bank = iban != null ? new BankAccount(iban, bic, null, null) : null;
                    builder.paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, refNo, refType, bank, null));
                }
            }

            for (Element ft : XmlHelper.children(header, "FreeText")) {
                builder.addNote(XmlHelper.text(ft));
            }
        }

        if (header == null) {
            builder.typeCode(CodecUtils.parseTypeCode(null, diagnostics));
        }

        int idx = 1;
        int lineIdx = 0;
        for (Element li : XmlHelper.children(inv, "LineItem")) {
            String id = CodecUtils.nonBlankOrDefault(XmlHelper.text(li, "LineItemID"), String.valueOf(idx++));
            String name = CodecUtils.nonBlankOrDefault(XmlHelper.text(li, "ProductName"), XmlHelper.text(li, "Description"));
            String desc = XmlHelper.text(li, "Description");
            BigDecimal qty = CodecUtils.parseDecimal(XmlHelper.text(li, "Quantity"));
            String unit = CodecUtils.nonBlankOrDefault(XmlHelper.text(li, "Unit"), "C62");
            BigDecimal unitPrice = CodecUtils.parseDecimal(XmlHelper.text(li, "UnitPrice"));
            BigDecimal lineAmt = CodecUtils.parseDecimal(XmlHelper.text(li, "LineAmount"));
            if (lineAmt == null && unitPrice != null && qty != null) {
                lineAmt = unitPrice.multiply(qty);
            }

            String sellerProdId = null;
            String buyerProdId = null;
            String stdProdId = null;
            Element prodIds = XmlHelper.firstChild(li, "ProductIDs");
            if (prodIds != null) {
                for (Element pid : XmlHelper.children(prodIds, "ProductID")) {
                    String type = CodecUtils.nonBlankOrDefault(XmlHelper.attr(pid, "Type"), "SELLER");
                    switch (type.toUpperCase()) {
                        case "BUYER" -> buyerProdId = XmlHelper.text(pid);
                        case "GTIN", "EAN", "STANDARD" -> stdProdId = XmlHelper.text(pid);
                        default -> sellerProdId = XmlHelper.text(pid);
                    }
                }
            }

            Element taxEl = XmlHelper.firstChild(li, "Tax");
            TaxCategory cat = CodecUtils.parseTaxCategory(XmlHelper.text(taxEl, "Category"), diagnostics,
                    "lineItems[" + lineIdx + "].taxCategory");
            BigDecimal rate = CodecUtils.parseDecimal(XmlHelper.text(taxEl, "Rate"));

            List<AllowanceCharge> lineAllowances = new ArrayList<>();
            int lineAllowanceIdx = 0;
            for (Element acEl : XmlHelper.children(li, "AllowanceCharge")) {
                lineAllowances.add(parseAllowanceCharge(acEl, diagnostics,
                        "lineItems[" + lineIdx + "].allowancesCharges[" + lineAllowanceIdx++ + "].taxCategory"));
            }
            lineIdx++;
            builder.addLineItem(new LineItem(
                    id, name, desc, qty, unit, unitPrice, BigDecimal.ONE, lineAmt,
                    sellerProdId, buyerProdId, stdProdId, cat, rate, lineAllowances,
                    XmlHelper.text(li, "OrderLineReference")
            ));
        }

        // Document-level allowances/charges (detail, not just Summary totals).
        int allowanceIdx = 0;
        for (Element acEl : XmlHelper.children(inv, "AllowanceCharge")) {
            builder.addAllowanceCharge(parseAllowanceCharge(acEl, diagnostics,
                    "allowancesCharges[" + allowanceIdx++ + "].taxCategory"));
        }
        Element summary = XmlHelper.firstChild(inv, "Summary");
        if (summary != null) {
            for (Element acEl : XmlHelper.children(summary, "AllowanceCharge")) {
                builder.addAllowanceCharge(parseAllowanceCharge(acEl, diagnostics,
                        "allowancesCharges[" + allowanceIdx++ + "].taxCategory"));
            }
        }
        if (summary != null) {
            BigDecimal lineTotal = CodecUtils.parseDecimal(XmlHelper.text(summary, "LineTotalAmount"));
            BigDecimal allowanceTotal = CodecUtils.parseDecimal(XmlHelper.text(summary, "AllowanceTotalAmount"));
            BigDecimal chargeTotal = CodecUtils.parseDecimal(XmlHelper.text(summary, "ChargeTotalAmount"));
            BigDecimal taxBasis = CodecUtils.parseDecimal(XmlHelper.text(summary, "TaxBasisTotalAmount"));
            BigDecimal taxTotal = CodecUtils.parseDecimal(XmlHelper.text(summary, "TaxTotalAmount"));
            BigDecimal grandTotal = CodecUtils.parseDecimal(XmlHelper.text(summary, "GrandTotalAmount"));
            BigDecimal payable = CodecUtils.parseDecimal(XmlHelper.text(summary, "PayableAmount"));
            if (payable == null) {
                payable = grandTotal;
            }

            Element tb = XmlHelper.firstChild(summary, "TaxBreakdown");
            if (tb != null) {
                int subtotalIdx = 0;
                for (Element t : XmlHelper.children(tb, "Tax")) {
                    builder.addTaxSubtotal(new TaxSubtotal(
                            CodecUtils.parseDecimal(XmlHelper.text(t, "BasisAmount")),
                            CodecUtils.parseDecimal(XmlHelper.text(t, "TaxAmount")),
                            CodecUtils.parseTaxCategory(XmlHelper.text(t, "Category"), diagnostics,
                                    "taxSubtotals[" + subtotalIdx++ + "].category"),
                            CodecUtils.parseDecimal(XmlHelper.text(t, "Rate")),
                            XmlHelper.text(t, "ExemptionReason")
                    ));
                }
            }

            builder.totals(new MonetaryTotals(
                    lineTotal != null ? lineTotal : taxBasis,
                    allowanceTotal, chargeTotal,
                    taxBasis != null ? taxBasis : lineTotal,
                    taxTotal,
                    grandTotal != null ? grandTotal : payable,
                    null, null, payable
            ));
        }

        String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "Header", "Version"), "3.0");
        CanonicalInvoice parsed = builder.build();
        CodecUtils.warnOnMissingParsedValues(parsed, diagnostics);
        return new ParseResult<>(parsed, version, diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("Yellowbill 3 codec supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnOnMissingValuesToSerialize(invoice, diagnostics, "CHF");
        if (invoice.seller() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "seller.name", "\"Unknown\"");
        }
        if (invoice.buyer() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "buyer.name", "\"Unknown\"");
        }
        Document doc = XmlHelper.newDocument();

        Element envelope = doc.createElement("Envelope");
        envelope.setAttribute("type", "ybInvoice");
        envelope.setAttribute("version", "3.0");
        doc.appendChild(envelope);

        Element envHeader = XmlHelper.appendEmpty(doc, envelope, "Header");
        XmlHelper.append(doc, envHeader, "From", invoice.seller() != null ? invoice.seller().name() : "Unknown");
        XmlHelper.append(doc, envHeader, "To", invoice.buyer() != null ? invoice.buyer().name() : "Unknown");
        XmlHelper.append(doc, envHeader, "UseCase", "CreateybInvoice");
        XmlHelper.append(doc, envHeader, "Version", "3.0.1");
        XmlHelper.append(doc, envHeader, "SoftwareName", "einvoice-converter-platform");

        Element body = XmlHelper.appendEmpty(doc, envelope, "Body");
        Element inv = XmlHelper.appendEmpty(doc, body, "Invoice");

        Element header = XmlHelper.appendEmpty(doc, inv, "Header");
        XmlHelper.append(doc, header, "DocumentType", invoice.typeCode().unCode());
        XmlHelper.append(doc, header, "DocumentID", CodecUtils.nonBlankOrDefault(invoice.documentNumber(), "INV-UNKNOWN"));
        LocalDate issueDate = invoice.issueDate() != null ? invoice.issueDate() : LocalDate.now();
        XmlHelper.append(doc, header, "DocumentDate", issueDate.format(CodecUtils.ISO_DATE));
        XmlHelper.append(doc, header, "Currency", CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "CHF"));
        XmlHelper.append(doc, header, "BuyerReference", invoice.buyerReference());
        XmlHelper.append(doc, header, "OrderReference", invoice.orderReference());
        XmlHelper.append(doc, header, "ContractReference", invoice.contractReference());

        if (invoice.billingPeriod() != null) {
            Element bp = XmlHelper.appendEmpty(doc, header, "BillingPeriod");
            if (invoice.billingPeriod().startDate() != null) {
                XmlHelper.append(doc, bp, "StartDate", invoice.billingPeriod().startDate().format(CodecUtils.ISO_DATE));
            }
            if (invoice.billingPeriod().endDate() != null) {
                XmlHelper.append(doc, bp, "EndDate", invoice.billingPeriod().endDate().format(CodecUtils.ISO_DATE));
            }
        }

        writeParty(doc, header, "SenderParty", null, invoice.seller());
        writeParty(doc, header, "RecipientParty", null, invoice.buyer());
        if (invoice.deliveryParty() != null) {
            writeParty(doc, header, "OtherParty", "DP", invoice.deliveryParty());
        }

        CodecUtils.warnIfPaymentTermsDiscountUnsupported(invoice, diagnostics, "Yellowbill 3");
        LocalDate dueDate = CodecUtils.effectiveDueDate(invoice, issueDate);
        if (invoice.paymentMeans() != null || dueDate != null || invoice.paymentTerms() != null) {
            Element pt = XmlHelper.appendEmpty(doc, header, "PaymentTerms");
            if (invoice.paymentTerms() != null) {
                XmlHelper.append(doc, pt, "Description", invoice.paymentTerms().description());
            }
            Element sp = XmlHelper.appendEmpty(doc, pt, "SinglePayment");
            if (dueDate != null) {
                XmlHelper.append(doc, sp, "DueDate", dueDate.format(CodecUtils.ISO_DATE));
            }
            if (invoice.paymentMeans() != null) {
                if (invoice.paymentMeans().bankAccount() != null) {
                    XmlHelper.append(doc, sp, "IBAN", invoice.paymentMeans().bankAccount().normalizedIban());
                    XmlHelper.append(doc, sp, "BIC", invoice.paymentMeans().bankAccount().bic());
                }
                XmlHelper.append(doc, sp, "ReferenceType", invoice.paymentMeans().referenceType());
                XmlHelper.append(doc, sp, "ReferenceNumber", invoice.paymentMeans().paymentReference());
            }
            XmlHelper.append(doc, sp, "PayableAmountCanBeModified", "false");
        }

        for (String note : invoice.notes()) {
            XmlHelper.append(doc, header, "FreeText", note);
        }

        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, diagnostics);
        int idx = 1;
        for (LineItem item : lines) {
            Element li = XmlHelper.appendEmpty(doc, inv, "LineItem");
            XmlHelper.append(doc, li, "LineItemID", CodecUtils.nonBlankOrDefault(item.id(), String.valueOf(idx++)));
            if (item.sellerItemId() != null || item.buyerItemId() != null || item.standardItemId() != null) {
                Element pids = XmlHelper.appendEmpty(doc, li, "ProductIDs");
                appendTypedId(doc, pids, "SELLER", item.sellerItemId());
                appendTypedId(doc, pids, "BUYER", item.buyerItemId());
                appendTypedId(doc, pids, "GTIN", item.standardItemId());
            }
            XmlHelper.append(doc, li, "ProductName", CodecUtils.nonBlankOrDefault(item.name(), "Item"));
            XmlHelper.append(doc, li, "Description", item.description());
            XmlHelper.append(doc, li, "Quantity", CodecUtils.formatQuantity(item.quantity()));
            XmlHelper.append(doc, li, "Unit", item.unitCode());
            XmlHelper.append(doc, li, "UnitPrice", CodecUtils.formatAmount(item.unitPrice() != null ? item.unitPrice() : item.lineExtensionAmount()));
            XmlHelper.append(doc, li, "LineAmount", CodecUtils.formatAmount(item.lineExtensionAmount()));
            XmlHelper.append(doc, li, "OrderLineReference", item.orderLineReference());
            for (AllowanceCharge ac : item.allowancesCharges()) {
                writeAllowanceCharge(doc, li, ac);
            }
            Element tax = XmlHelper.appendEmpty(doc, li, "Tax");
            XmlHelper.append(doc, tax, "Category", item.taxCategory().code());
            if (item.taxRatePercent() != null) {
                XmlHelper.append(doc, tax, "Rate", CodecUtils.formatRate(item.taxRatePercent()));
            }
        }

        // Document-level allowances/charges in detail, so they survive a
        // round-trip instead of collapsing into Summary totals only.
        for (AllowanceCharge ac : invoice.allowancesCharges()) {
            writeAllowanceCharge(doc, inv, ac);
        }

        Element summary = XmlHelper.appendEmpty(doc, inv, "Summary");
        BigDecimal net = CodecUtils.effectiveTaxExclusiveAmount(invoice);
        BigDecimal lineExt = CodecUtils.effectiveLineExtensionAmount(invoice);
        BigDecimal taxTotal = CodecUtils.effectiveTaxTotalAmount(invoice);
        BigDecimal gross = CodecUtils.effectiveTaxInclusiveAmount(invoice);
        BigDecimal payable = CodecUtils.effectivePayableAmount(invoice);

        XmlHelper.append(doc, summary, "LineTotalAmount", CodecUtils.formatAmount(lineExt));
        BigDecimal allowanceTotal = CodecUtils.effectiveAllowanceTotalAmount(invoice);
        if (allowanceTotal != null) {
            XmlHelper.append(doc, summary, "AllowanceTotalAmount", CodecUtils.formatAmount(allowanceTotal));
        }
        BigDecimal chargeTotal = CodecUtils.effectiveChargeTotalAmount(invoice);
        if (chargeTotal != null) {
            XmlHelper.append(doc, summary, "ChargeTotalAmount", CodecUtils.formatAmount(chargeTotal));
        }
        XmlHelper.append(doc, summary, "TaxBasisTotalAmount", CodecUtils.formatAmount(net));
        XmlHelper.append(doc, summary, "TaxTotalAmount", CodecUtils.formatAmount(taxTotal));

        Element tb = XmlHelper.appendEmpty(doc, summary, "TaxBreakdown");
        List<TaxSubtotal> taxSubtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);
        for (int i = 0; i < taxSubtotals.size(); i++) {
            TaxSubtotal ts = taxSubtotals.get(i);
            Element t = XmlHelper.appendEmpty(doc, tb, "Tax");
            XmlHelper.append(doc, t, "Category", CodecUtils.taxCategoryCodeOrDefault(ts, diagnostics, i));
            XmlHelper.append(doc, t, "Rate", CodecUtils.formatRate(ts.ratePercent()));
            XmlHelper.append(doc, t, "BasisAmount", CodecUtils.formatAmount(ts.taxableAmount()));
            XmlHelper.append(doc, t, "TaxAmount", CodecUtils.formatAmount(ts.taxAmount()));
            XmlHelper.append(doc, t, "ExemptionReason", ts.exemptionReason());
        }
        XmlHelper.append(doc, summary, "GrandTotalAmount", CodecUtils.formatAmount(gross));
        XmlHelper.append(doc, summary, "PayableAmount", CodecUtils.formatAmount(payable));

        return new SerializeResult(XmlHelper.toPrettyXmlBytes(doc), "application/xml", "xml", diagnostics);
    }

    private AllowanceCharge parseAllowanceCharge(Element el, List<ConversionDiagnostic> diagnostics, String categoryFieldPath) {
        String indicator = XmlHelper.text(el, "ChargeIndicator");
        if (indicator == null) {
            indicator = XmlHelper.attr(el, "ChargeIndicator");
        }
        boolean charge;
        if (indicator != null) {
            charge = Boolean.parseBoolean(indicator.trim());
        } else {
            String type = CodecUtils.nonBlankOrDefault(XmlHelper.attr(el, "Type"), "");
            charge = "CHARGE".equalsIgnoreCase(type) || "SURCHARGE".equalsIgnoreCase(type);
        }
        String reason = XmlHelper.text(el, "Reason");
        if (reason == null) {
            reason = XmlHelper.text(el, "AllowanceChargeReason");
        }
        String reasonCode = XmlHelper.text(el, "ReasonCode");
        if (reasonCode == null) {
            reasonCode = XmlHelper.text(el, "AllowanceChargeReasonCode");
        }
        BigDecimal amount = CodecUtils.parseDecimal(XmlHelper.text(el, "Amount"));
        BigDecimal baseAmount = CodecUtils.parseDecimal(XmlHelper.text(el, "BaseAmount"));
        BigDecimal multiplier = CodecUtils.parseDecimal(XmlHelper.text(el, "MultiplierPercent"));
        if (multiplier == null) {
            multiplier = CodecUtils.parseDecimal(XmlHelper.text(el, "MultiplierFactorNumeric"));
        }
        if (multiplier == null) {
            multiplier = CodecUtils.parseDecimal(XmlHelper.text(el, "Percent"));
        }
        Element taxEl = XmlHelper.firstChild(el, "Tax");
        if (taxEl == null) {
            taxEl = XmlHelper.firstChild(el, "TaxCategory");
        }
        String categoryCode = taxEl != null ? XmlHelper.text(taxEl, "Category") : null;
        if (categoryCode == null && taxEl != null) {
            categoryCode = XmlHelper.text(taxEl, "ID");
        }
        BigDecimal taxRate = taxEl != null ? CodecUtils.parseDecimal(XmlHelper.text(taxEl, "Rate")) : null;
        if (taxRate == null && taxEl != null) {
            taxRate = CodecUtils.parseDecimal(XmlHelper.text(taxEl, "Percent"));
        }
        return new AllowanceCharge(charge, reason, reasonCode, amount, baseAmount, multiplier,
                categoryCode != null || taxRate != null
                        ? CodecUtils.parseTaxCategory(categoryCode, diagnostics, categoryFieldPath) : null,
                taxRate);
    }

    private void writeAllowanceCharge(Document doc, Element parent, AllowanceCharge ac) {
        Element el = XmlHelper.appendEmpty(doc, parent, "AllowanceCharge");
        XmlHelper.append(doc, el, "ChargeIndicator", String.valueOf(ac.chargeIndicator()));
        XmlHelper.append(doc, el, "ReasonCode", ac.reasonCode());
        XmlHelper.append(doc, el, "Reason", ac.reason());
        if (ac.multiplierPercent() != null) {
            XmlHelper.append(doc, el, "MultiplierPercent", CodecUtils.formatRate(ac.multiplierPercent()));
        }
        // A missing amount is omitted (and warned about by the serialize audit)
        // rather than written as an invented 0.00.
        if (ac.amount() != null) {
            XmlHelper.append(doc, el, "Amount", CodecUtils.formatAmount(ac.amount()));
        }
        if (ac.baseAmount() != null) {
            XmlHelper.append(doc, el, "BaseAmount", CodecUtils.formatAmount(ac.baseAmount()));
        }
        if (ac.taxCategory() != null || ac.taxRatePercent() != null) {
            Element tax = XmlHelper.appendEmpty(doc, el, "Tax");
            if (ac.taxCategory() != null) {
                XmlHelper.append(doc, tax, "Category", ac.taxCategory().code());
            }
            if (ac.taxRatePercent() != null) {
                XmlHelper.append(doc, tax, "Rate", CodecUtils.formatRate(ac.taxRatePercent()));
            }
        }
    }

    private Party parseParty(Element el) {
        if (el == null) {
            return null;
        }
        Element epEl = XmlHelper.firstChild(el, "EndpointID");
        ElectronicAddress ep = epEl != null
                ? new ElectronicAddress(XmlHelper.attr(epEl, "Scheme"), XmlHelper.text(epEl))
                : null;
        String partyId = XmlHelper.text(el, "SenderAssignedAccountID");
        if (partyId == null) {
            partyId = XmlHelper.text(el, "PartyID");
        }
        String name = XmlHelper.text(el, "Name");
        String taxId = XmlHelper.text(el, "TaxID");
        List<TaxRegistration> taxes = taxId != null ? List.of(TaxRegistration.vat(taxId)) : List.of();

        PostalAddress addr = new PostalAddress(
                XmlHelper.text(el, "Street"),
                XmlHelper.text(el, "HouseNumber"),
                null,
                XmlHelper.text(el, "ZIP"),
                XmlHelper.text(el, "City"),
                null,
                XmlHelper.text(el, "Country")
        );

        String contactName = XmlHelper.text(el, "ContactInformation", "Name");
        String phone = null;
        String email = null;
        Element ci = XmlHelper.firstChild(el, "ContactInformation");
        if (ci != null) {
            for (Element comm : XmlHelper.children(ci, "Communication")) {
                String type = CodecUtils.nonBlankOrDefault(XmlHelper.text(comm, "Type"), "");
                String val = XmlHelper.text(comm, "Value");
                if ("EM".equalsIgnoreCase(type)) {
                    email = val;
                } else if ("TE".equalsIgnoreCase(type) || "AL".equalsIgnoreCase(type)) {
                    phone = val;
                }
            }
        }
        Contact contact = new Contact(contactName, phone, email);
        return new Party(name, null, partyId, ep, taxes, addr.isEmpty() ? null : addr, contact.isEmpty() ? null : contact);
    }

    private void writeParty(Document doc, Element parent, String tagName, String typeAttr, Party party) {
        if (party == null) {
            return;
        }
        Element el = XmlHelper.appendEmpty(doc, parent, tagName);
        if (typeAttr != null) {
            el.setAttribute("Type", typeAttr);
        }
        if (party.electronicAddress() != null && party.electronicAddress().value() != null) {
            Element ep = XmlHelper.append(doc, el, "EndpointID", party.electronicAddress().value());
            if (ep != null && party.electronicAddress().scheme() != null) {
                ep.setAttribute("Scheme", party.electronicAddress().scheme());
            }
        }
        XmlHelper.append(doc, el, "SenderAssignedAccountID", party.partyId());
        XmlHelper.append(doc, el, "Name", party.name());
        party.vatId().ifPresent(v -> XmlHelper.append(doc, el, "TaxID", v));
        if (party.address() != null && !party.address().isEmpty()) {
            XmlHelper.append(doc, el, "Street", party.address().fullStreetLine());
            XmlHelper.append(doc, el, "ZIP", party.address().postalCode());
            XmlHelper.append(doc, el, "City", party.address().city());
            XmlHelper.append(doc, el, "Country", party.address().countryCode());
        }
        if (party.contact() != null && !party.contact().isEmpty()) {
            Element ci = XmlHelper.appendEmpty(doc, el, "ContactInformation");
            XmlHelper.append(doc, ci, "Name", party.contact().name());
            if (party.contact().phone() != null) {
                Element comm = XmlHelper.appendEmpty(doc, ci, "Communication");
                XmlHelper.append(doc, comm, "Type", "TE");
                XmlHelper.append(doc, comm, "Value", party.contact().phone());
            }
            if (party.contact().email() != null) {
                Element comm = XmlHelper.appendEmpty(doc, ci, "Communication");
                XmlHelper.append(doc, comm, "Type", "EM");
                XmlHelper.append(doc, comm, "Value", party.contact().email());
            }
        }
    }

    private void appendTypedId(Document doc, Element parent, String type, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        Element el = XmlHelper.append(doc, parent, "ProductID", value);
        if (el != null) {
            el.setAttribute("Type", type);
        }
    }
}
