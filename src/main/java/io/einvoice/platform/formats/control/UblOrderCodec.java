package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.LineItem;
import io.einvoice.platform.documents.entity.CanonicalOrder;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.Contact;
import io.einvoice.platform.documents.entity.DocumentReference;
import io.einvoice.platform.documents.entity.ElectronicAddress;
import io.einvoice.platform.documents.entity.MonetaryTotals;
import io.einvoice.platform.documents.entity.OrderLineItem;
import io.einvoice.platform.documents.entity.Party;
import io.einvoice.platform.documents.entity.PostalAddress;
import io.einvoice.platform.documents.entity.TaxRegistration;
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
 * OASIS UBL 2.1 Order codec (Peppol Order / BIS Ordering 3.0).
 *
 * This is a separate format from {@link UblInvoiceCodec} (FormatId {@code UBL_ORDER}
 * vs {@code UBL_21}) on purpose: an Order document (root {@code Order} in the
 * {@code Order-2} namespace) must never be detected as an Invoice, and vice versa.
 * Detection is unambiguous because each codec only matches its own root element.
 */
@ApplicationScoped
public class UblOrderCodec implements FormatCodec {

    public static final String NS_ORDER = "urn:oasis:names:specification:ubl:schema:xsd:Order-2";
    public static final String NS_CAC = UblInvoiceCodec.NS_CAC;
    public static final String NS_CBC = UblInvoiceCodec.NS_CBC;

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.UBL_ORDER,
            "UBL 2.1 Order (Peppol Ordering 3.0)",
            "2.1",
            "OASIS Universal Business Language 2.1 Order aligned with Peppol BIS Ordering 3.0.",
            "application/xml",
            List.of("application/xml", "text/xml"),
            "xml",
            Set.of(DocumentType.ORDER),
            EnumSet.of(
                    FormatCapability.LINE_ITEMS,
                    FormatCapability.DELIVERY_PARTY,
                    FormatCapability.BUYER_REFERENCE,
                    FormatCapability.ORDER_REFERENCE,
                    FormatCapability.NOTES,
                    FormatCapability.ELECTRONIC_ADDRESS,
                    FormatCapability.CONTRACT_REFERENCE,
                    FormatCapability.ADDITIONAL_REFERENCES,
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
            return DetectionResult.noMatch(FormatId.UBL_ORDER);
        }
        Element root = maybeDoc.get().getDocumentElement();
        String ns = root.getNamespaceURI();
        String local = XmlHelper.localName(root);

        if (NS_ORDER.equals(ns) && "Order".equals(local)) {
            String ublVersion = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "UBLVersionID"), "2.1");
            return new DetectionResult(FormatId.UBL_ORDER, DocumentType.ORDER, 0.99, ublVersion,
                    "Matched UBL 2.x Order namespace and root element");
        }
        if ("Order".equals(local) && XmlHelper.firstChild(root, "BuyerCustomerParty") != null) {
            return new DetectionResult(FormatId.UBL_ORDER, DocumentType.ORDER, 0.88, "2.1",
                    "Matched UBL structure via BuyerCustomerParty element");
        }
        return DetectionResult.noMatch(FormatId.UBL_ORDER);
    }

    @Override
    public ParseResult<CanonicalOrder> parse(byte[] rawContent, DocumentType documentType) {
        if (documentType != null && documentType != DocumentType.ORDER) {
            throw new IllegalArgumentException("UBL Order codec supports ORDER documents only, not " + documentType);
        }
        Document doc = XmlHelper.parse(rawContent);
        Element root = doc.getDocumentElement();
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();

        String documentNumber = XmlHelper.text(root, "ID");
        LocalDate issueDate = CodecUtils.parseFlexibleDate(XmlHelper.text(root, "IssueDate"));
        String rawCurrency = XmlHelper.text(root, "DocumentCurrencyCode");
        CodecUtils.warnDefaultedIdentity(diagnostics, rawCurrency, "currencyCode", "\"CHF\"");
        CodecUtils.warnDefaultedIdentity(diagnostics, documentNumber, "documentNumber", "\"PO-UNKNOWN\"");
        CodecUtils.warnDefaultedIdentity(diagnostics,
                issueDate != null ? issueDate.toString() : null, "issueDate", "today's date");
        String currencyCode = CodecUtils.nonBlankOrDefault(rawCurrency, "CHF");
        String buyerReference = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "CustomerReference"),
                XmlHelper.text(root, "BuyerReference"));
        String contractReference = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "Contract", "ID"),
                XmlHelper.text(root, "ContractDocumentReference", "ID"));

        Element buyerWrapper = XmlHelper.firstChild(root, "BuyerCustomerParty");
        Party buyer = buyerWrapper != null ? parseParty(XmlHelper.firstChild(buyerWrapper, "Party")) : null;
        Element sellerWrapper = XmlHelper.firstChild(root, "SellerSupplierParty");
        Party seller = sellerWrapper != null ? parseParty(XmlHelper.firstChild(sellerWrapper, "Party")) : null;

        Party deliveryParty = null;
        LocalDate requestedDeliveryDate = null;
        Element deliveryEl = XmlHelper.firstChild(root, "Delivery");
        if (deliveryEl != null) {
            Element delPartyEl = XmlHelper.firstChild(deliveryEl, "DeliveryParty");
            Element delLocEl = XmlHelper.firstChild(deliveryEl, "DeliveryLocation");
            String delName = delPartyEl != null ? XmlHelper.text(delPartyEl, "PartyName", "Name") : null;
            PostalAddress delAddr = delLocEl != null ? parseAddress(XmlHelper.firstChild(delLocEl, "Address")) : null;
            if (delName != null || (delAddr != null && !delAddr.isEmpty())) {
                deliveryParty = new Party(delName, null, null, null, List.of(), delAddr, null);
            }
            Element requestedEl = XmlHelper.firstChild(deliveryEl, "RequestedDeliveryPeriod");
            if (requestedEl != null) {
                requestedDeliveryDate = CodecUtils.parseFlexibleDate(XmlHelper.text(requestedEl, "EndDate"));
                if (requestedDeliveryDate == null) {
                    requestedDeliveryDate = CodecUtils.parseFlexibleDate(XmlHelper.text(requestedEl, "StartDate"));
                }
            }
        }

        List<String> notes = new ArrayList<>();
        for (Element noteEl : XmlHelper.children(root, "Note")) {
            String note = XmlHelper.text(noteEl);
            if (note != null) {
                notes.add(note);
            }
        }

        List<DocumentReference> additionalReferences = new ArrayList<>();
        for (Element refEl : XmlHelper.children(root, "AdditionalDocumentReference")) {
            String id = XmlHelper.text(refEl, "ID");
            if (id != null) {
                additionalReferences.add(new DocumentReference(
                        id,
                        CodecUtils.parseFlexibleDate(XmlHelper.text(refEl, "IssueDate")),
                        XmlHelper.text(refEl, "DocumentTypeCode"),
                        XmlHelper.text(refEl, "DocumentType")));
            }
        }

        MonetaryTotals totals = null;
        Element amtEl = XmlHelper.firstChild(root, "AnticipatedMonetaryTotal");
        Element taxTotalEl = XmlHelper.firstChild(root, "TaxTotal");
        if (amtEl != null || taxTotalEl != null) {
            totals = new MonetaryTotals(
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "LineExtensionAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "AllowanceTotalAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "ChargeTotalAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "TaxExclusiveAmount")) : null,
                    taxTotalEl != null ? CodecUtils.parseDecimal(XmlHelper.text(taxTotalEl, "TaxAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "TaxInclusiveAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "PrepaidAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "PayableRoundingAmount")) : null,
                    amtEl != null ? CodecUtils.parseDecimal(XmlHelper.text(amtEl, "PayableAmount")) : null
            );
        }

        List<OrderLineItem> lineItems = new ArrayList<>();
        for (Element orderLineEl : XmlHelper.children(root, "OrderLine")) {
            Element lineEl = XmlHelper.firstChild(orderLineEl, "LineItem");
            if (lineEl == null) {
                continue;
            }
            lineItems.add(parseLineItem(lineEl));
        }

        for (int i = 0; i < lineItems.size(); i++) {
            OrderLineItem item = lineItems.get(i);
            String path = "lineItems[" + i + "]";
            CodecUtils.warnMissingNumericValue(diagnostics, item.quantity(), path + ".quantity");
            CodecUtils.warnMissingNumericValue(diagnostics, item.unitPrice(), path + ".unitPrice");
            CodecUtils.warnMissingNumericValue(diagnostics, item.lineExtensionAmount(),
                    path + ".lineExtensionAmount");
        }
        if (totals == null || totals.payableAmount() == null) {
            CodecUtils.warnMissingNumericValue(diagnostics, null, "totals.payableAmount");
        }

        CanonicalOrder order = new CanonicalOrder(
                documentNumber, issueDate, requestedDeliveryDate, currencyCode,
                buyerReference, contractReference, buyer, seller, deliveryParty,
                lineItems, totals, notes, additionalReferences);
        String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(root, "UBLVersionID"), "2.1");
        return new ParseResult<>(order, version, diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalOrder order)) {
            throw new IllegalArgumentException("UBL Order codec supports ORDER documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnDefaultedIdentity(diagnostics, order.currencyCode(), "currencyCode", "\"CHF\"");
        CodecUtils.warnDefaultedIdentity(diagnostics, order.documentNumber(), "documentNumber", "\"PO-UNKNOWN\"");
        CodecUtils.warnDefaultedIdentity(diagnostics,
                order.issueDate() != null ? order.issueDate().toString() : null, "issueDate", "today's date");
        for (int i = 0; i < order.lineItems().size(); i++) {
            CodecUtils.warnDefaultedIdentity(diagnostics, order.lineItems().get(i).name(),
                    "lineItems[" + i + "].name", "\"Item\"");
        }

        Document doc = XmlHelper.newDocument();
        Element root = doc.createElementNS(NS_ORDER, "Order");
        root.setAttribute("xmlns:cac", NS_CAC);
        root.setAttribute("xmlns:cbc", NS_CBC);
        doc.appendChild(root);

        String currency = CodecUtils.nonBlankOrDefault(order.currencyCode(), "CHF");
        String docNum = CodecUtils.nonBlankOrDefault(order.documentNumber(), "PO-UNKNOWN");
        LocalDate issueDate = order.issueDate() != null ? order.issueDate() : LocalDate.now();

        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:UBLVersionID", "2.1");
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:CustomizationID",
                "urn:fdc:peppol.eu:2017:poacc:ordering:3.0");
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:ProfileID", "urn:fdc:peppol.eu:2017:poacc:ordering:01:1.0");
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:ID", docNum);
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:IssueDate", issueDate.format(CodecUtils.ISO_DATE));
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:OrderTypeCode", "220");
        for (String note : order.notes()) {
            XmlHelper.appendNS(doc, root, NS_CBC, "cbc:Note", note);
        }
        XmlHelper.appendNS(doc, root, NS_CBC, "cbc:DocumentCurrencyCode", currency);
        if (order.buyerReference() != null) {
            XmlHelper.appendNS(doc, root, NS_CBC, "cbc:CustomerReference", order.buyerReference());
        }
        if (order.contractReference() != null) {
            Element ref = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:Contract");
            XmlHelper.appendNS(doc, ref, NS_CBC, "cbc:ID", order.contractReference());
        }
        for (DocumentReference ref : order.additionalReferences()) {
            Element refEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:AdditionalDocumentReference");
            XmlHelper.appendNS(doc, refEl, NS_CBC, "cbc:ID", ref.id());
            if (ref.issueDate() != null) {
                XmlHelper.appendNS(doc, refEl, NS_CBC, "cbc:IssueDate", ref.issueDate().format(CodecUtils.ISO_DATE));
            }
            XmlHelper.appendNS(doc, refEl, NS_CBC, "cbc:DocumentTypeCode", ref.typeCode());
            XmlHelper.appendNS(doc, refEl, NS_CBC, "cbc:DocumentType", ref.description());
        }

        Element buyerWrap = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:BuyerCustomerParty");
        writeParty(doc, buyerWrap, order.buyer());
        Element sellerWrap = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:SellerSupplierParty");
        writeParty(doc, sellerWrap, order.seller());

        if (order.deliveryParty() != null || order.requestedDeliveryDate() != null) {
            Element delEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:Delivery");
            if (order.deliveryParty() != null
                    && order.deliveryParty().address() != null && !order.deliveryParty().address().isEmpty()) {
                Element locEl = XmlHelper.appendEmptyNS(doc, delEl, NS_CAC, "cac:DeliveryLocation");
                writeAddress(doc, locEl, "cac:Address", order.deliveryParty().address());
            }
            // UBL DeliveryType sequence: RequestedDeliveryPeriod precedes DeliveryParty.
            if (order.requestedDeliveryDate() != null) {
                Element periodEl = XmlHelper.appendEmptyNS(doc, delEl, NS_CAC, "cac:RequestedDeliveryPeriod");
                XmlHelper.appendNS(doc, periodEl, NS_CBC, "cbc:EndDate",
                        order.requestedDeliveryDate().format(CodecUtils.ISO_DATE));
            }
            if (order.deliveryParty() != null && order.deliveryParty().name() != null) {
                Element dpEl = XmlHelper.appendEmptyNS(doc, delEl, NS_CAC, "cac:DeliveryParty");
                Element pnEl = XmlHelper.appendEmptyNS(doc, dpEl, NS_CAC, "cac:PartyName");
                XmlHelper.appendNS(doc, pnEl, NS_CBC, "cbc:Name", order.deliveryParty().name());
            }
        }

        MonetaryTotals totals = order.totals();
        BigDecimal lineExtension = totals != null && totals.lineExtensionAmount() != null
                ? totals.lineExtensionAmount() : sumLineExtensions(order.lineItems());
        if (totals == null || totals.lineExtensionAmount() == null) {
            CodecUtils.warnDefaultedNumericValue(diagnostics, null, "totals.lineExtensionAmount",
                    "derived from the sum of the line extension amounts");
        }
        BigDecimal payable = totals != null && totals.payableAmount() != null
                ? totals.payableAmount() : lineExtension;
        if (totals == null || totals.payableAmount() == null) {
            CodecUtils.warnDefaultedNumericValue(diagnostics, null, "totals.payableAmount",
                    "derived from the line extension total");
        }
        BigDecimal taxExclusive = totals != null && totals.taxExclusiveAmount() != null
                ? totals.taxExclusiveAmount() : lineExtension;
        if (totals != null && totals.taxExclusiveAmount() == null) {
            CodecUtils.warnDefaultedNumericValue(diagnostics, null, "totals.taxExclusiveAmount",
                    "derived from the line extension total");
        }
        BigDecimal taxInclusive = totals != null && totals.taxInclusiveAmount() != null
                ? totals.taxInclusiveAmount() : payable;
        if (totals != null && totals.taxInclusiveAmount() == null) {
            CodecUtils.warnDefaultedNumericValue(diagnostics, null, "totals.taxInclusiveAmount",
                    "derived from the payable amount");
        }
        if (totals != null && totals.taxTotalAmount() != null) {
            Element taxTotalEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:TaxTotal");
            appendCurrencyAmount(doc, taxTotalEl, "cbc:TaxAmount", totals.taxTotalAmount(), currency);
        }
        Element amtEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:AnticipatedMonetaryTotal");
        appendCurrencyAmount(doc, amtEl, "cbc:LineExtensionAmount", lineExtension, currency);
        appendCurrencyAmount(doc, amtEl, "cbc:TaxExclusiveAmount", taxExclusive, currency);
        appendCurrencyAmount(doc, amtEl, "cbc:TaxInclusiveAmount", taxInclusive, currency);
        if (totals != null && totals.allowanceTotalAmount() != null) {
            appendCurrencyAmount(doc, amtEl, "cbc:AllowanceTotalAmount", totals.allowanceTotalAmount(), currency);
        }
        if (totals != null && totals.chargeTotalAmount() != null) {
            appendCurrencyAmount(doc, amtEl, "cbc:ChargeTotalAmount", totals.chargeTotalAmount(), currency);
        }
        if (totals != null && totals.prepaidAmount() != null) {
            appendCurrencyAmount(doc, amtEl, "cbc:PrepaidAmount", totals.prepaidAmount(), currency);
        }
        if (totals != null && totals.roundingAmount() != null) {
            appendCurrencyAmount(doc, amtEl, "cbc:PayableRoundingAmount", totals.roundingAmount(), currency);
        }
        appendCurrencyAmount(doc, amtEl, "cbc:PayableAmount", payable, currency);

        java.util.Set<String> usedLineIds = new java.util.HashSet<>();
        for (OrderLineItem item : order.lineItems()) {
            if (item.id() != null && !item.id().isBlank()) {
                usedLineIds.add(item.id());
            }
        }
        int nextFallbackId = 1;
        for (int i = 0; i < order.lineItems().size(); i++) {
            OrderLineItem item = order.lineItems().get(i);
            String path = "lineItems[" + i + "]";
            CodecUtils.warnDefaultedNumericValue(diagnostics, item.quantity(), path + ".quantity",
                    "defaulted to quantity 1");
            CodecUtils.warnDefaultedNumericValue(diagnostics, item.unitPrice(), path + ".unitPrice",
                    "defaulted to 0.00");
            CodecUtils.warnDefaultedNumericValue(diagnostics, item.lineExtensionAmount(),
                    path + ".lineExtensionAmount", "derived from quantity * unit price or defaulted to 0.00");
            Element orderLineEl = XmlHelper.appendEmptyNS(doc, root, NS_CAC, "cac:OrderLine");
            Element lineEl = XmlHelper.appendEmptyNS(doc, orderLineEl, NS_CAC, "cac:LineItem");
            String lineId = item.id();
            if (lineId == null || lineId.isBlank()) {
                while (usedLineIds.contains(String.valueOf(nextFallbackId))) {
                    nextFallbackId++;
                }
                lineId = String.valueOf(nextFallbackId++);
                usedLineIds.add(lineId);
                diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", path + ".id",
                        path + ".id is missing; a unique fallback line id \"" + lineId
                                + "\" was assigned instead of being carried over from the source."));
            }
            XmlHelper.appendNS(doc, lineEl, NS_CBC, "cbc:ID", lineId);
            Element qtyEl = XmlHelper.appendNS(doc, lineEl, NS_CBC, "cbc:Quantity", CodecUtils.formatQuantity(item.quantity()));
            if (qtyEl != null) {
                qtyEl.setAttribute("unitCode", item.unitCode());
            }
            appendCurrencyAmount(doc, lineEl, "cbc:LineExtensionAmount",
                    item.lineExtensionAmount() != null ? item.lineExtensionAmount()
                            : lineAmount(item), currency);
            if (item.requestedDeliveryDate() != null) {
                Element itemDel = XmlHelper.appendEmptyNS(doc, lineEl, NS_CAC, "cac:Delivery");
                Element periodEl = XmlHelper.appendEmptyNS(doc, itemDel, NS_CAC, "cac:RequestedDeliveryPeriod");
                XmlHelper.appendNS(doc, periodEl, NS_CBC, "cbc:EndDate",
                        item.requestedDeliveryDate().format(CodecUtils.ISO_DATE));
            }
            Element priceEl = XmlHelper.appendEmptyNS(doc, lineEl, NS_CAC, "cac:Price");
            appendCurrencyAmount(doc, priceEl, "cbc:PriceAmount", item.unitPrice(), currency);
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
                // No scheme in the canonical model: schemeID 0160 (GTIN) is assumed, not carried over.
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
        }

        return new SerializeResult(XmlHelper.toPrettyXmlBytes(doc), "application/xml", "xml", diagnostics);
    }

    private OrderLineItem parseLineItem(Element lineEl) {
        String id = XmlHelper.text(lineEl, "ID");
        Element qtyEl = XmlHelper.firstChild(lineEl, "Quantity");
        BigDecimal qty = CodecUtils.parseDecimal(XmlHelper.text(qtyEl));
        String unitCode = CodecUtils.nonBlankOrDefault(XmlHelper.attr(qtyEl, "unitCode"), "C62");
        BigDecimal lineExt = CodecUtils.parseDecimal(XmlHelper.text(lineEl, "LineExtensionAmount"));
        Element priceEl = XmlHelper.firstChild(lineEl, "Price");
        BigDecimal unitPrice = CodecUtils.parseDecimal(XmlHelper.text(priceEl, "PriceAmount"));
        LocalDate requested = null;
        Element delEl = XmlHelper.firstChild(lineEl, "Delivery");
        if (delEl != null) {
            Element periodEl = XmlHelper.firstChild(delEl, "RequestedDeliveryPeriod");
            if (periodEl != null) {
                requested = CodecUtils.parseFlexibleDate(XmlHelper.text(periodEl, "EndDate"));
                if (requested == null) {
                    requested = CodecUtils.parseFlexibleDate(XmlHelper.text(periodEl, "StartDate"));
                }
            }
        }
        Element itemEl = XmlHelper.firstChild(lineEl, "Item");
        String name = XmlHelper.text(itemEl, "Name");
        String desc = XmlHelper.text(itemEl, "Description");
        String buyerId = XmlHelper.text(itemEl, "BuyersItemIdentification", "ID");
        String sellerId = XmlHelper.text(itemEl, "SellersItemIdentification", "ID");
        String stdId = XmlHelper.text(itemEl, "StandardItemIdentification", "ID");
        return new OrderLineItem(id, name, desc, qty, unitCode, unitPrice, lineExt,
                sellerId, buyerId, stdId, requested);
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
                ? new Contact(XmlHelper.text(contactEl, "Name"), XmlHelper.text(contactEl, "Telephone"),
                        XmlHelper.text(contactEl, "ElectronicMail"))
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

    private void appendCurrencyAmount(Document doc, Element parent, String qName, BigDecimal amount, String currency) {
        Element el = XmlHelper.appendNS(doc, parent, NS_CBC, qName, CodecUtils.formatAmount(amount));
        if (el != null) {
            el.setAttribute("currencyID", currency);
        }
    }

    private static BigDecimal sumLineExtensions(List<OrderLineItem> items) {
        return items.stream()
                .map(i -> i.lineExtensionAmount() != null ? i.lineExtensionAmount() : lineAmount(i))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal lineAmount(OrderLineItem item) {
        if (item.quantity() != null && item.unitPrice() != null) {
            return item.quantity().multiply(item.unitPrice());
        }
        return BigDecimal.ZERO;
    }
}
