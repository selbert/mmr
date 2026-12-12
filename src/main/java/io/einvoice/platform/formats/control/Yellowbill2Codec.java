package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.BankAccount;
import io.einvoice.platform.documents.entity.Contact;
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
 * Swiss PostFinance Yellowbill 2.0 (ybInvoice 2.0.x) XML codec.
 * Root hierarchy: /Envelope/Body/Bill
 */
@ApplicationScoped
public class Yellowbill2Codec implements FormatCodec {

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.YELLOWBILL_2,
            "PostFinance Yellowbill 2 (ybInvoice 2.0)",
            "2.0.5",
            "Swiss PostFinance Yellowbill 2.0 eBill / B2B XML format (/Envelope/Body/Bill).",
            "application/xml",
            List.of("application/xml", "text/xml"),
            "xml",
            Set.of(DocumentType.INVOICE),
            EnumSet.of(
                    FormatCapability.LINE_ITEMS,
                    FormatCapability.TAX_BREAKDOWN,
                    FormatCapability.MULTIPLE_TAX_RATES,
                    FormatCapability.PAYMENT_TERMS,
                    FormatCapability.BANK_ACCOUNT,
                    FormatCapability.QR_REFERENCE,
                    FormatCapability.ORDER_REFERENCE,
                    FormatCapability.BUYER_REFERENCE,
                    FormatCapability.CREDIT_NOTE,
                    FormatCapability.NOTES,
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
            return DetectionResult.noMatch(FormatId.YELLOWBILL_2);
        }
        Element root = maybeDoc.get().getDocumentElement();
        if (!"Envelope".equals(XmlHelper.localName(root))) {
            return DetectionResult.noMatch(FormatId.YELLOWBILL_2);
        }
        Element bill = XmlHelper.path(root, "Body", "Bill");
        if (bill != null) {
            String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "Header", "Version"), "2.0");
            String typeAttr = XmlHelper.attr(root, "type");
            double conf = "ybInvoice".equalsIgnoreCase(typeAttr) || version.startsWith("2") ? 0.99 : 0.95;
            return new DetectionResult(FormatId.YELLOWBILL_2, DocumentType.INVOICE, conf, version,
                    "Matched Yellowbill 2 XML structure (/Envelope/Body/Bill)");
        }
        return DetectionResult.noMatch(FormatId.YELLOWBILL_2);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        Document doc = XmlHelper.parse(rawContent);
        Element root = doc.getDocumentElement();
        Element bill = XmlHelper.path(root, "Body", "Bill");
        if (bill == null) {
            throw new IllegalArgumentException("Missing /Envelope/Body/Bill element in Yellowbill 2 document");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();

        Element header = XmlHelper.firstChild(bill, "Header");
        if (header != null) {
            String docType = XmlHelper.text(header, "DocumentType");
            boolean credit = "CREDITNOTE".equalsIgnoreCase(docType) || "CREDIT".equalsIgnoreCase(docType);
            if (docType == null || docType.isBlank()) {
                diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", "typeCode",
                        "typeCode is missing in the source document; it will be defaulted to "
                                + "INVOICE (380, commercial invoice) instead of being carried over from the source."));
            } else if (!credit && !"INVOICE".equalsIgnoreCase(docType) && !"380".equals(docType.trim())) {
                // Yellowbill 2 only knows INVOICE/CREDITNOTE; anything else collapses to a plain invoice.
                diagnostics.add(ConversionDiagnostic.warning("LOSS_TYPE_CODE", "typeCode",
                        "Document type '" + docType.trim() + "' is not a recognized Yellowbill 2 type "
                                + "(INVOICE/CREDITNOTE); it is collapsed to a commercial invoice (380) "
                                + "and the original type is lost."));
            }
            builder.typeCode(credit ? InvoiceTypeCode.CREDIT_NOTE : InvoiceTypeCode.COMMERCIAL_INVOICE);
            builder.documentNumber(XmlHelper.text(header, "DocumentID"));
            LocalDate issueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(header, "DocumentDate"));
            builder.issueDate(issueDate);
            String rawCurrency = XmlHelper.text(header, "Currency");
            CodecUtils.warnDefaultedIdentity(diagnostics, rawCurrency, "currencyCode", "\"CHF\"");
            builder.currencyCode(CodecUtils.nonBlankOrDefault(rawCurrency, "CHF"));

            Element sellerEl = XmlHelper.firstChild(header, "SenderParty");
            if (sellerEl == null) {
                sellerEl = XmlHelper.firstChild(header, "BillerParty");
            }
            builder.seller(parseParty(sellerEl));
            builder.buyer(parseParty(XmlHelper.firstChild(header, "RecipientParty")));

            String orderRef = XmlHelper.text(header, "AccountAssignment", "OrderReference", "ReferenceValue");
            if (orderRef == null) {
                orderRef = XmlHelper.text(header, "OrderReference");
            }
            builder.orderReference(orderRef);
            builder.buyerReference(XmlHelper.text(header, "AccountAssignment", "BuyerReference"));

            Element payInfo = XmlHelper.firstChild(header, "PaymentInformation");
            if (payInfo != null) {
                LocalDate due = CodecUtils.parseFlexibleDate(XmlHelper.text(payInfo, "PaymentDueDate"));
                builder.dueDate(due);
                String iban = XmlHelper.text(payInfo, "IBAN");
                if (iban == null) {
                    iban = XmlHelper.text(payInfo, "QRIBAN");
                }
                String bic = XmlHelper.text(payInfo, "BIC");
                String refNo = XmlHelper.text(payInfo, "ReferenceNo");
                if (refNo == null) {
                    refNo = XmlHelper.text(payInfo, "QRReference");
                }
                String refType = XmlHelper.text(payInfo, "ReferenceType");
                if (refType == null && refNo != null) {
                    refType = SwissQrReferenceUtils.inferReferenceType(refNo);
                }
                BankAccount bank = iban != null ? new BankAccount(iban, bic, null, null) : null;
                builder.paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, refNo, refType, bank, null));

                String termsDesc = XmlHelper.text(payInfo, "PaymentTerms");
                if (termsDesc != null || due != null) {
                    builder.paymentTerms(new PaymentTerms(termsDesc, due,
                            CodecUtils.netDaysBetween(issueDate, due), null, null));
                }
            }

            for (Element ft : XmlHelper.children(header, "FreeText")) {
                builder.addNote(XmlHelper.text(ft));
            }
        }

        if (header == null) {
            builder.typeCode(CodecUtils.parseTypeCode(null, diagnostics));
        }

        // Line items: support both /Bill/LineItems/LineItem and /Bill/LineItem
        List<Element> lineEls = new ArrayList<>();
        Element lineItemsWrapper = XmlHelper.firstChild(bill, "LineItems");
        if (lineItemsWrapper != null) {
            lineEls.addAll(XmlHelper.children(lineItemsWrapper, "LineItem"));
        }
        lineEls.addAll(XmlHelper.children(bill, "LineItem"));

        int idx = 1;
        for (Element li : lineEls) {
            String id = CodecUtils.nonBlankOrDefault(XmlHelper.text(li, "LineItemID"), String.valueOf(idx++));
            String name = CodecUtils.nonBlankOrDefault(XmlHelper.text(li, "ProductName"), XmlHelper.text(li, "Description"));
            String desc = XmlHelper.text(li, "Description");
            BigDecimal qty = CodecUtils.parseDecimal(XmlHelper.text(li, "Quantity"));
            String unit = CodecUtils.nonBlankOrDefault(XmlHelper.text(li, "Unit"), "C62");
            BigDecimal price = CodecUtils.parseDecimal(XmlHelper.text(li, "UnitPrice"));
            BigDecimal lineAmt = CodecUtils.parseDecimal(XmlHelper.text(li, "LineAmount"));
            if (lineAmt == null && price != null && qty != null) {
                lineAmt = price.multiply(qty);
            }
            BigDecimal taxRate = CodecUtils.parseDecimal(XmlHelper.text(li, "Tax", "Rate"));
            if (taxRate == null) {
                taxRate = CodecUtils.parseDecimal(XmlHelper.text(li, "TaxRate"));
            }
            TaxCategory cat = taxRate != null && taxRate.compareTo(BigDecimal.ZERO) == 0
                    ? TaxCategory.ZERO_RATED : TaxCategory.STANDARD;

            builder.addLineItem(new LineItem(
                    id, name, desc, qty, unit, price, BigDecimal.ONE, lineAmt,
                    XmlHelper.text(li, "SellerProductID"),
                    XmlHelper.text(li, "BuyerProductID"),
                    XmlHelper.text(li, "GTIN"),
                    cat, taxRate, List.of(), null
            ));
        }

        Element summary = XmlHelper.firstChild(bill, "Summary");
        if (summary != null) {
            BigDecimal subTotal = CodecUtils.parseDecimal(XmlHelper.text(summary, "SubTotal"));
            BigDecimal totalTax = CodecUtils.parseDecimal(XmlHelper.text(summary, "TotalTax"));
            BigDecimal totalAmt = CodecUtils.parseDecimal(XmlHelper.text(summary, "TotalAmount"));

            Element taxWrapper = XmlHelper.firstChild(summary, "Tax");
            if (taxWrapper != null) {
                for (Element td : XmlHelper.children(taxWrapper, "TaxDetail")) {
                    BigDecimal rate = CodecUtils.parseDecimal(XmlHelper.text(td, "Rate"));
                    BigDecimal base = CodecUtils.parseDecimal(XmlHelper.text(td, "BaseAmount"));
                    BigDecimal amt = CodecUtils.parseDecimal(XmlHelper.text(td, "TaxAmount"));
                    TaxCategory cat = rate != null && rate.compareTo(BigDecimal.ZERO) == 0
                            ? TaxCategory.ZERO_RATED : TaxCategory.STANDARD;
                    builder.addTaxSubtotal(new TaxSubtotal(base, amt, cat, rate, null));
                }
                if (totalTax == null) {
                    totalTax = CodecUtils.parseDecimal(XmlHelper.text(taxWrapper, "TotalTax"));
                }
            }
            builder.totals(new MonetaryTotals(
                    subTotal, null, null, subTotal, totalTax, totalAmt, null, null, totalAmt
            ));
        }

        String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "Header", "Version"), "2.0");
        CanonicalInvoice parsed = builder.build();
        CodecUtils.warnOnMissingParsedValues(parsed, diagnostics);
        return new ParseResult<>(parsed, version, diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("Yellowbill 2 codec supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnOnMissingValuesToSerialize(invoice, diagnostics, "CHF");
        CodecUtils.warnIfLineAllowancesUnsupported(invoice, diagnostics, "Yellowbill 2");
        CodecUtils.warnIfTypeCodeCollapsed(invoice, diagnostics, "Yellowbill 2");
        CodecUtils.warnIfTaxCategoryCollapsed(invoice, diagnostics, "Yellowbill 2");
        if (invoice.seller() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "seller.name", "\"Unknown\"");
        }
        if (invoice.buyer() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "buyer.name", "\"Unknown\"");
        }
        Document doc = XmlHelper.newDocument();

        Element envelope = doc.createElement("Envelope");
        envelope.setAttribute("type", "ybInvoice");
        doc.appendChild(envelope);

        // Envelope Header
        Element envHeader = XmlHelper.appendEmpty(doc, envelope, "Header");
        XmlHelper.append(doc, envHeader, "From", invoice.seller() != null ? invoice.seller().name() : "Unknown");
        XmlHelper.append(doc, envHeader, "To", invoice.buyer() != null ? invoice.buyer().name() : "Unknown");
        XmlHelper.append(doc, envHeader, "UseCase", "CreateybInvoice");
        XmlHelper.append(doc, envHeader, "Version", "2.0.5");
        XmlHelper.append(doc, envHeader, "SoftwareName", "einvoice-converter-platform");

        Element body = XmlHelper.appendEmpty(doc, envelope, "Body");
        Element bill = XmlHelper.appendEmpty(doc, body, "Bill");

        // Bill Header
        Element header = XmlHelper.appendEmpty(doc, bill, "Header");
        XmlHelper.append(doc, header, "DocumentType",
                invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE ? "CREDITNOTE" : "INVOICE");
        XmlHelper.append(doc, header, "DocumentID", CodecUtils.nonBlankOrDefault(invoice.documentNumber(), "INV-UNKNOWN"));
        LocalDate issueDate = invoice.issueDate() != null ? invoice.issueDate() : LocalDate.now();
        XmlHelper.append(doc, header, "DocumentDate", issueDate.format(CodecUtils.ISO_DATE));
        XmlHelper.append(doc, header, "Currency", CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "CHF"));

        writeParty(doc, header, "SenderParty", invoice.seller());
        writeParty(doc, header, "RecipientParty", invoice.buyer());

        if (invoice.orderReference() != null || invoice.buyerReference() != null) {
            Element aa = XmlHelper.appendEmpty(doc, header, "AccountAssignment");
            if (invoice.orderReference() != null) {
                Element or = XmlHelper.appendEmpty(doc, aa, "OrderReference");
                XmlHelper.append(doc, or, "ReferenceValue", invoice.orderReference());
            }
            XmlHelper.append(doc, aa, "BuyerReference", invoice.buyerReference());
        }

        CodecUtils.warnIfPaymentTermsDiscountUnsupported(invoice, diagnostics, "Yellowbill 2");
        LocalDate dueDate = CodecUtils.effectiveDueDate(invoice, issueDate);
        if (invoice.paymentMeans() != null || dueDate != null || invoice.paymentTerms() != null) {
            Element pi = XmlHelper.appendEmpty(doc, header, "PaymentInformation");
            if (dueDate != null) {
                XmlHelper.append(doc, pi, "PaymentDueDate", dueDate.format(CodecUtils.ISO_DATE));
            }
            if (invoice.paymentMeans() != null) {
                if (invoice.paymentMeans().bankAccount() != null) {
                    XmlHelper.append(doc, pi, "IBAN", invoice.paymentMeans().bankAccount().normalizedIban());
                    XmlHelper.append(doc, pi, "BIC", invoice.paymentMeans().bankAccount().bic());
                }
                XmlHelper.append(doc, pi, "ReferenceType", invoice.paymentMeans().referenceType());
                XmlHelper.append(doc, pi, "ReferenceNo", invoice.paymentMeans().paymentReference());
            }
            if (invoice.paymentTerms() != null) {
                XmlHelper.append(doc, pi, "PaymentTerms", invoice.paymentTerms().description());
            }
        }

        for (String note : invoice.notes()) {
            XmlHelper.append(doc, header, "FreeText", note);
        }

        // LineItems
        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, diagnostics);
        Element lineItemsEl = XmlHelper.appendEmpty(doc, bill, "LineItems");
        int idx = 1;
        for (LineItem item : lines) {
            Element li = XmlHelper.appendEmpty(doc, lineItemsEl, "LineItem");
            XmlHelper.append(doc, li, "LineItemID", CodecUtils.nonBlankOrDefault(item.id(), String.valueOf(idx++)));
            XmlHelper.append(doc, li, "SellerProductID", item.sellerItemId());
            XmlHelper.append(doc, li, "BuyerProductID", item.buyerItemId());
            XmlHelper.append(doc, li, "GTIN", item.standardItemId());
            XmlHelper.append(doc, li, "ProductName", CodecUtils.nonBlankOrDefault(item.name(), "Item"));
            XmlHelper.append(doc, li, "Description", item.description());
            XmlHelper.append(doc, li, "Quantity", CodecUtils.formatQuantity(item.quantity()));
            XmlHelper.append(doc, li, "Unit", item.unitCode());
            XmlHelper.append(doc, li, "UnitPrice", CodecUtils.formatAmount(item.unitPrice() != null ? item.unitPrice() : item.lineExtensionAmount()));
            XmlHelper.append(doc, li, "LineAmount", CodecUtils.formatAmount(item.lineExtensionAmount()));
            if (item.taxRatePercent() != null) {
                Element tax = XmlHelper.appendEmpty(doc, li, "Tax");
                XmlHelper.append(doc, tax, "Rate", CodecUtils.formatRate(item.taxRatePercent()));
            }
        }

        // Summary
        Element summary = XmlHelper.appendEmpty(doc, bill, "Summary");
        BigDecimal net = CodecUtils.effectiveTaxExclusiveAmount(invoice);
        BigDecimal taxTotal = CodecUtils.effectiveTaxTotalAmount(invoice);
        BigDecimal gross = CodecUtils.effectivePayableAmount(invoice);

        XmlHelper.append(doc, summary, "SubTotal", CodecUtils.formatAmount(net));
        Element taxWrap = XmlHelper.appendEmpty(doc, summary, "Tax");
        XmlHelper.append(doc, taxWrap, "TotalTax", CodecUtils.formatAmount(taxTotal));
        for (TaxSubtotal ts : CodecUtils.effectiveTaxSubtotals(invoice, diagnostics)) {
            Element td = XmlHelper.appendEmpty(doc, taxWrap, "TaxDetail");
            XmlHelper.append(doc, td, "Rate", CodecUtils.formatRate(ts.ratePercent()));
            XmlHelper.append(doc, td, "BaseAmount", CodecUtils.formatAmount(ts.taxableAmount()));
            XmlHelper.append(doc, td, "TaxAmount", CodecUtils.formatAmount(ts.taxAmount()));
        }
        XmlHelper.append(doc, summary, "TotalAmount", CodecUtils.formatAmount(gross));

        return new SerializeResult(XmlHelper.toPrettyXmlBytes(doc), "application/xml", "xml", diagnostics);
    }

    private Party parseParty(Element el) {
        if (el == null) {
            return null;
        }
        String name = XmlHelper.text(el, "Name");
        if (name == null) {
            name = XmlHelper.text(el, "CompanyName");
        }
        String partyId = XmlHelper.text(el, "PartyID");
        String vat = XmlHelper.text(el, "TaxID");
        if (vat == null) {
            vat = XmlHelper.text(el, "VATNumber");
        }
        List<TaxRegistration> taxes = vat != null ? List.of(TaxRegistration.vat(vat)) : List.of();

        PostalAddress addr = new PostalAddress(
                XmlHelper.text(el, "Street"),
                XmlHelper.text(el, "HouseNumber"),
                null,
                XmlHelper.text(el, "ZIP"),
                XmlHelper.text(el, "City"),
                null,
                XmlHelper.text(el, "Country")
        );
        Contact contact = new Contact(
                XmlHelper.text(el, "ContactName"),
                XmlHelper.text(el, "Phone"),
                XmlHelper.text(el, "Email")
        );
        return new Party(name, null, partyId, null, taxes, addr.isEmpty() ? null : addr, contact.isEmpty() ? null : contact);
    }

    private void writeParty(Document doc, Element parent, String tagName, Party party) {
        if (party == null) {
            return;
        }
        Element el = XmlHelper.appendEmpty(doc, parent, tagName);
        XmlHelper.append(doc, el, "PartyID", party.partyId());
        XmlHelper.append(doc, el, "Name", party.name());
        party.vatId().ifPresent(v -> XmlHelper.append(doc, el, "TaxID", v));
        if (party.address() != null && !party.address().isEmpty()) {
            XmlHelper.append(doc, el, "Street", party.address().fullStreetLine());
            XmlHelper.append(doc, el, "ZIP", party.address().postalCode());
            XmlHelper.append(doc, el, "City", party.address().city());
            XmlHelper.append(doc, el, "Country", party.address().countryCode());
        }
        if (party.contact() != null && !party.contact().isEmpty()) {
            XmlHelper.append(doc, el, "ContactName", party.contact().name());
            XmlHelper.append(doc, el, "Phone", party.contact().phone());
            XmlHelper.append(doc, el, "Email", party.contact().email());
        }
    }
}
