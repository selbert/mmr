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
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * SAP IDoc INVOIC02 / INVOIC01 XML codec.
 * Supports standard EDI_DC40 control record and E1EDK*, E1EDP*, E1EDS01 segments.
 */
@ApplicationScoped
public class SapIdocInvoicCodec implements FormatCodec {

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.SAP_IDOC_INVOIC,
            "SAP IDoc INVOIC02 (XML)",
            "INVOIC02",
            "SAP Intermediate Document XML for invoices (INVOIC01/INVOIC02 with EDI_DC40, E1EDK*, E1EDP*, E1EDS01).",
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
                    FormatCapability.ORDER_REFERENCE,
                    FormatCapability.BUYER_REFERENCE,
                    FormatCapability.DELIVERY_PARTY,
                    FormatCapability.CREDIT_NOTE,
                    FormatCapability.NOTES,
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
            return DetectionResult.noMatch(FormatId.SAP_IDOC_INVOIC);
        }
        Element root = maybeDoc.get().getDocumentElement();
        String local = XmlHelper.localName(root);
        Element idocEl = "IDOC".equals(local) ? root : XmlHelper.firstChild(root, "IDOC");
        if (idocEl == null) {
            return DetectionResult.noMatch(FormatId.SAP_IDOC_INVOIC);
        }
        String mestyp = XmlHelper.text(idocEl, "EDI_DC40", "MESTYP");
        String idoctyp = XmlHelper.text(idocEl, "EDI_DC40", "IDOCTYP");
        if ("INVOIC02".equalsIgnoreCase(local) || "INVOIC01".equalsIgnoreCase(local)
                || "INVOIC".equalsIgnoreCase(mestyp)
                || (idoctyp != null && idoctyp.toUpperCase().startsWith("INVOIC"))) {
            String version = CodecUtils.nonBlankOrDefault(idoctyp, local);
            return new DetectionResult(FormatId.SAP_IDOC_INVOIC, DocumentType.INVOICE, 0.98, version,
                    "Matched SAP IDoc INVOIC XML (IDOCTYP=" + version + ", MESTYP=" + mestyp + ")");
        }
        return DetectionResult.noMatch(FormatId.SAP_IDOC_INVOIC);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        Document doc = XmlHelper.parse(rawContent);
        Element root = doc.getDocumentElement();
        Element idoc = "IDOC".equals(XmlHelper.localName(root)) ? root : XmlHelper.firstChild(root, "IDOC");
        if (idoc == null) {
            throw new IllegalArgumentException("Missing <IDOC> element in SAP IDoc XML");
        }

        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();

        String version = CodecUtils.nonBlankOrDefault(XmlHelper.text(idoc, "EDI_DC40", "IDOCTYP"), "INVOIC02");

        String sellerVat = null;
        String buyerVat = null;
        Element k01 = XmlHelper.firstChild(idoc, "E1EDK01");
        if (k01 != null) {
            String rawCurrency = XmlHelper.text(k01, "CURCY");
            CodecUtils.warnDefaultedIdentity(diagnostics, rawCurrency, "currencyCode", "\"EUR\"");
            builder.currencyCode(CodecUtils.nonBlankOrDefault(rawCurrency, "EUR"));
            builder.documentNumber(XmlHelper.text(k01, "BELNR"));
            builder.typeCode(CodecUtils.parseTypeCode(XmlHelper.text(k01, "BSART"), diagnostics));
            sellerVat = XmlHelper.text(k01, "EIGENUINR");
            buyerVat = XmlHelper.text(k01, "KUNDEUINR");
        } else {
            builder.typeCode(CodecUtils.parseTypeCode(null, diagnostics));
        }

        // References (E1EDK02)
        String paymentRef = null;
        LocalDate issueDate = null;
        for (Element k02 : XmlHelper.children(idoc, "E1EDK02")) {
            String qualf = XmlHelper.text(k02, "QUALF");
            String belnr = XmlHelper.text(k02, "BELNR");
            String datum = XmlHelper.text(k02, "DATUM");
            if (qualf == null || belnr == null) {
                continue;
            }
            switch (qualf) {
                case "001" -> builder.orderReference(belnr);
                case "009" -> {
                    builder.documentNumber(belnr);
                    if (datum != null) {
                        issueDate = CodecUtils.parseFlexibleDate(datum);
                        builder.issueDate(issueDate);
                    }
                }
                case "012", "016" -> builder.despatchAdviceReference(belnr);
                case "017" -> builder.buyerReference(belnr);
                case "044" -> paymentRef = belnr;
                default -> { }
            }
        }

        // Dates (E1EDK03)
        LocalDate dueDate = null;
        for (Element k03 : XmlHelper.children(idoc, "E1EDK03")) {
            String iddat = XmlHelper.text(k03, "IDDAT");
            LocalDate date = CodecUtils.parseFlexibleDate(XmlHelper.text(k03, "DATUM"));
            if (iddat == null || date == null) {
                continue;
            }
            switch (iddat) {
                case "012", "026" -> {
                    issueDate = date;
                    builder.issueDate(date);
                }
                case "028" -> {
                    dueDate = date;
                    builder.dueDate(date);
                }
                case "024" -> builder.taxPointDate(date);
                default -> { }
            }
        }

        // Partners (E1EDKA1)
        Party seller = null;
        Party buyer = null;
        Party delivery = null;
        for (Element ka1 : XmlHelper.children(idoc, "E1EDKA1")) {
            String parvw = CodecUtils.nonBlankOrDefault(XmlHelper.text(ka1, "PARVW"), "");
            Party p = parsePartner(ka1, ("RS".equals(parvw) || "LF".equals(parvw) || "BK".equals(parvw)) ? sellerVat
                    : (("RE".equals(parvw) || "AG".equals(parvw)) ? buyerVat : null));
            switch (parvw) {
                case "RS", "LF", "BK" -> {
                    if (seller == null || "RS".equals(parvw)) {
                        seller = p;
                    }
                }
                case "RE", "AG" -> {
                    if (buyer == null || "RE".equals(parvw)) {
                        buyer = p;
                    }
                }
                case "WE" -> delivery = p;
                default -> { }
            }
        }
        builder.seller(seller);
        builder.buyer(buyer);
        builder.deliveryParty(delivery);

        // Bank details (E1EDK28)
        BankAccount bankAccount = null;
        Element k28 = XmlHelper.firstChild(idoc, "E1EDK28");
        if (k28 != null) {
            String iban = XmlHelper.text(k28, "IBAN");
            if (iban == null) {
                iban = XmlHelper.text(k28, "ACNUM");
            }
            String bic = XmlHelper.text(k28, "BRNUM");
            String accName = XmlHelper.text(k28, "ACNAM");
            String bankName = XmlHelper.text(k28, "BNAME");
            if (iban != null) {
                bankAccount = new BankAccount(iban, bic, accName, bankName);
            }
        }
        if (bankAccount != null || paymentRef != null) {
            builder.paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, paymentRef,
                    SwissQrReferenceUtils.inferReferenceType(paymentRef),
                    bankAccount, null));
        }

        // Payment terms (E1EDK18)
        Element k18 = XmlHelper.firstChild(idoc, "E1EDK18");
        if (k18 != null || dueDate != null) {
            String termsTxt = k18 != null ? XmlHelper.text(k18, "ZTERM_TXT") : null;
            Integer days = null;
            if (k18 != null && XmlHelper.text(k18, "TAGE") != null) {
                try {
                    days = Integer.parseInt(XmlHelper.text(k18, "TAGE"));
                } catch (NumberFormatException ignored) {
                }
            }
            BigDecimal disc = k18 != null ? CodecUtils.parseDecimal(XmlHelper.text(k18, "PRZNT")) : null;
            Integer discountDays = null;
            if (k18 != null && XmlHelper.text(k18, "ZBD1T") != null) {
                try {
                    discountDays = Integer.parseInt(XmlHelper.text(k18, "ZBD1T"));
                } catch (NumberFormatException ignored) {
                }
            }
            if (days == null) {
                // No explicit day count: derive net days from issue date to due date.
                days = CodecUtils.netDaysBetween(issueDate, dueDate);
            }
            builder.paymentTerms(new PaymentTerms(termsTxt, dueDate, days, disc, discountDays));
        }

        // Header notes (E1EDKT1/E1EDKT2)
        for (Element kt1 : XmlHelper.children(idoc, "E1EDKT1")) {
            StringBuilder sb = new StringBuilder();
            for (Element kt2 : XmlHelper.children(kt1, "E1EDKT2")) {
                String line = XmlHelper.text(kt2, "TDLINE");
                if (line != null) {
                    if (!sb.isEmpty()) {
                        sb.append(' ');
                    }
                    sb.append(line);
                }
            }
            if (!sb.isEmpty()) {
                builder.addNote(sb.toString());
            }
        }

        // Line items (E1EDP01)
        int lineIdx = 1;
        int linePos = 0;
        for (Element p01 : XmlHelper.children(idoc, "E1EDP01")) {
            String id = CodecUtils.nonBlankOrDefault(XmlHelper.text(p01, "POSEX"), String.valueOf(lineIdx++));
            BigDecimal qty = CodecUtils.parseDecimal(XmlHelper.text(p01, "MENGE"));
            String unit = CodecUtils.nonBlankOrDefault(XmlHelper.text(p01, "MENEE"), "C62");
            BigDecimal netwr = CodecUtils.parseDecimal(XmlHelper.text(p01, "NETWR"));

            String orderLineRef = null;
            for (Element p02 : XmlHelper.children(p01, "E1EDP02")) {
                if ("001".equals(XmlHelper.text(p02, "QUALF"))) {
                    orderLineRef = XmlHelper.text(p02, "ZEILE");
                }
            }

            String buyerItemId = null;
            String sellerItemId = null;
            String stdItemId = null;
            String itemName = null;
            for (Element p19 : XmlHelper.children(p01, "E1EDP19")) {
                String q = CodecUtils.nonBlankOrDefault(XmlHelper.text(p19, "QUALF"), "");
                String idtnr = XmlHelper.text(p19, "IDTNR");
                String ktext = XmlHelper.text(p19, "KTEXT");
                if (ktext != null && itemName == null) {
                    itemName = ktext;
                }
                switch (q) {
                    case "001" -> buyerItemId = idtnr;
                    case "002" -> sellerItemId = idtnr;
                    case "003" -> stdItemId = idtnr;
                    default -> { }
                }
            }

            BigDecimal unitPrice = null;
            for (Element p26 : XmlHelper.children(p01, "E1EDP26")) {
                String q = XmlHelper.text(p26, "QUALF");
                BigDecimal betrg = CodecUtils.parseDecimal(XmlHelper.text(p26, "BETRG"));
                if ("003".equals(q) && netwr == null) {
                    netwr = betrg;
                } else if ("001".equals(q) || "002".equals(q)) {
                    unitPrice = betrg;
                }
            }
            if (unitPrice == null && netwr != null && qty != null && qty.compareTo(BigDecimal.ZERO) != 0) {
                // No E1EDP26 unit price segment: derive net/qty, but say so —
                // the rounded quotient is not source data.
                unitPrice = netwr.divide(qty, 2, RoundingMode.HALF_UP);
                diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                        "lineItems[" + linePos + "].unitPrice",
                        "SAP IDoc line " + id + " carries no unit price (E1EDP26); derived "
                                + unitPrice.toPlainString() + " as net amount / quantity"));
            }

            BigDecimal taxRate = null;
            Element p04 = XmlHelper.firstChild(p01, "E1EDP04");
            if (p04 != null) {
                taxRate = CodecUtils.parseDecimal(XmlHelper.text(p04, "MSATZ"));
            }
            TaxCategory taxCat = taxRate != null && taxRate.compareTo(BigDecimal.ZERO) == 0
                    ? TaxCategory.ZERO_RATED : TaxCategory.STANDARD;

            builder.addLineItem(new LineItem(
                    id, CodecUtils.nonBlankOrDefault(itemName, "Item " + id), null,
                    qty, unit, unitPrice, BigDecimal.ONE, netwr,
                    sellerItemId, buyerItemId, stdItemId, taxCat, taxRate, List.of(), orderLineRef
            ));
            linePos++;
        }

        // Header Taxes (E1EDK04)
        BigDecimal headerNet = null;
        BigDecimal headerTax = null;
        BigDecimal headerGross = null;
        for (Element s01 : XmlHelper.children(idoc, "E1EDS01")) {
            String sumid = XmlHelper.text(s01, "SUMID");
            BigDecimal summe = CodecUtils.parseDecimal(XmlHelper.text(s01, "SUMME"));
            if (sumid == null || summe == null) {
                continue;
            }
            switch (sumid) {
                case "010", "002" -> {
                    if (headerNet == null || "010".equals(sumid)) {
                        headerNet = summe;
                    }
                }
                case "005", "007" -> headerTax = summe;
                case "011", "003" -> {
                    if (headerGross == null || "011".equals(sumid)) {
                        headerGross = summe;
                    }
                }
                default -> { }
            }
        }

        int taxIdx = 0;
        for (Element k04 : XmlHelper.children(idoc, "E1EDK04")) {
            BigDecimal rate = CodecUtils.parseDecimal(XmlHelper.text(k04, "MSATZ"));
            BigDecimal taxAmt = CodecUtils.parseDecimal(XmlHelper.text(k04, "MWSBT"));
            // E1EDK04 carries rate and tax amount but no taxable basis.
            // Reverse-engineer it only when that is mathematically determined
            // (rate > 0), and warn; never substitute the header net, which is
            // wrong whenever more than one rate applies.
            BigDecimal basis = null;
            if (taxAmt != null && rate != null && rate.compareTo(BigDecimal.ZERO) > 0) {
                basis = taxAmt.multiply(BigDecimal.valueOf(100)).divide(rate, 2, RoundingMode.HALF_UP);
                diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                        "taxSubtotals[" + taxIdx + "].taxableAmount",
                        "SAP IDoc E1EDK04 carries no taxable basis; derived "
                                + basis.toPlainString() + " from tax amount and rate"));
            } else {
                diagnostics.add(ConversionDiagnostic.warning("MISSING_NUMERIC_VALUE",
                        "taxSubtotals[" + taxIdx + "].taxableAmount",
                        "SAP IDoc E1EDK04 carries no taxable basis and it cannot be derived "
                                + "(missing/zero rate or tax amount); left empty"));
            }
            TaxCategory cat = rate != null && rate.compareTo(BigDecimal.ZERO) == 0
                    ? TaxCategory.ZERO_RATED : TaxCategory.STANDARD;
            builder.addTaxSubtotal(new TaxSubtotal(basis, taxAmt, cat, rate, null));
            taxIdx++;
        }

        builder.totals(new MonetaryTotals(
                headerNet, null, null, headerNet, headerTax, headerGross, null, null, headerGross
        ));

        CanonicalInvoice parsed = builder.build();
        CodecUtils.warnOnMissingParsedValues(parsed, diagnostics);
        return new ParseResult<>(parsed, version, diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("SAP IDoc INVOIC codec currently supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnOnMissingValuesToSerialize(invoice, diagnostics, "EUR");
        CodecUtils.warnIfLineAllowancesUnsupported(invoice, diagnostics, "SAP IDoc INVOIC");
        CodecUtils.warnIfTypeCodeCollapsed(invoice, diagnostics, "SAP IDoc INVOIC");
        CodecUtils.warnIfTaxCategoryCollapsed(invoice, diagnostics, "SAP IDoc INVOIC");
        if (invoice.seller() == null || invoice.seller().partyId() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "seller.partyId", "\"SENDER\"");
        }
        if (invoice.buyer() == null || invoice.buyer().partyId() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "buyer.partyId", "\"RECEIVER\"");
        }
        Document doc = XmlHelper.newDocument();

        Element root = doc.createElement("INVOIC02");
        doc.appendChild(root);

        Element idoc = XmlHelper.appendEmpty(doc, root, "IDOC");
        idoc.setAttribute("BEGIN", "1");

        String currency = CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "EUR");
        String docNum = CodecUtils.nonBlankOrDefault(invoice.documentNumber(), "INV-UNKNOWN");
        LocalDate issueDate = invoice.issueDate() != null ? invoice.issueDate() : LocalDate.now();

        // Control record
        Element dc40 = appendSegment(doc, idoc, "EDI_DC40");
        XmlHelper.append(doc, dc40, "TABNAM", "EDI_DC40");
        XmlHelper.append(doc, dc40, "DIRECT", "1");
        XmlHelper.append(doc, dc40, "IDOCTYP", "INVOIC02");
        XmlHelper.append(doc, dc40, "MESTYP", "INVOIC");
        XmlHelper.append(doc, dc40, "SNDPOR", "EINVOICE");
        XmlHelper.append(doc, dc40, "SNDPRT", "LS");
        XmlHelper.append(doc, dc40, "SNDPRN", invoice.seller() != null && invoice.seller().partyId() != null
                ? invoice.seller().partyId() : "SENDER");
        XmlHelper.append(doc, dc40, "RCVPOR", "XMLPORT");
        XmlHelper.append(doc, dc40, "RCVPRT", "LS");
        XmlHelper.append(doc, dc40, "RCVPRN", invoice.buyer() != null && invoice.buyer().partyId() != null
                ? invoice.buyer().partyId() : "RECEIVER");

        // Header General Data (E1EDK01)
        Element k01 = appendSegment(doc, idoc, "E1EDK01");
        XmlHelper.append(doc, k01, "CURCY", currency);
        if (invoice.buyer() != null) {
            invoice.buyer().vatId().ifPresent(v -> XmlHelper.append(doc, k01, "KUNDEUINR", v));
        }
        if (invoice.seller() != null) {
            invoice.seller().vatId().ifPresent(v -> XmlHelper.append(doc, k01, "EIGENUINR", v));
        }
        XmlHelper.append(doc, k01, "BSART", invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE ? "CRME" : "INVO");
        XmlHelper.append(doc, k01, "BELNR", docNum);

        // Partners (E1EDKA1)
        writePartner(doc, idoc, "RS", invoice.seller());
        writePartner(doc, idoc, "RE", invoice.buyer());
        if (invoice.deliveryParty() != null) {
            writePartner(doc, idoc, "WE", invoice.deliveryParty());
        }

        // References (E1EDK02)
        appendRef(doc, idoc, "009", docNum, issueDate);
        if (invoice.orderReference() != null) {
            appendRef(doc, idoc, "001", invoice.orderReference(), null);
        }
        if (invoice.despatchAdviceReference() != null) {
            appendRef(doc, idoc, "012", invoice.despatchAdviceReference(), null);
        }
        if (invoice.buyerReference() != null) {
            appendRef(doc, idoc, "017", invoice.buyerReference(), null);
        }
        if (invoice.paymentMeans() != null && invoice.paymentMeans().paymentReference() != null) {
            appendRef(doc, idoc, "044", invoice.paymentMeans().paymentReference(), null);
        }

        // Dates (E1EDK03)
        appendDate(doc, idoc, "012", issueDate);
        LocalDate dueDate = invoice.dueDate() != null ? invoice.dueDate()
                : (invoice.paymentTerms() != null ? invoice.paymentTerms().dueDate() : null);
        if (dueDate != null) {
            appendDate(doc, idoc, "028", dueDate);
        }

        // Taxes (E1EDK04)
        List<TaxSubtotal> taxSubtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);
        for (int i = 0; i < taxSubtotals.size(); i++) {
            TaxSubtotal ts = taxSubtotals.get(i);
            Element k04 = appendSegment(doc, idoc, "E1EDK04");
            XmlHelper.append(doc, k04, "MWSKZ", CodecUtils.taxCategoryCodeOrDefault(ts, diagnostics, i));
            XmlHelper.append(doc, k04, "MSATZ", CodecUtils.formatRate(ts.ratePercent()));
            XmlHelper.append(doc, k04, "MWSBT", CodecUtils.formatAmount(ts.taxAmount()));
        }

        // Payment terms (E1EDK18)
        if (invoice.paymentTerms() != null) {
            Element k18 = appendSegment(doc, idoc, "E1EDK18");
            XmlHelper.append(doc, k18, "QUALF", "001");
            if (invoice.paymentTerms().netDays() != null) {
                XmlHelper.append(doc, k18, "TAGE", String.valueOf(invoice.paymentTerms().netDays()));
            }
            if (invoice.paymentTerms().discountPercent() != null) {
                XmlHelper.append(doc, k18, "PRZNT", CodecUtils.formatRate(invoice.paymentTerms().discountPercent()));
            }
            if (invoice.paymentTerms().discountDays() != null) {
                XmlHelper.append(doc, k18, "ZBD1T", String.valueOf(invoice.paymentTerms().discountDays()));
            }
            XmlHelper.append(doc, k18, "ZTERM_TXT", invoice.paymentTerms().description());
        }

        // Bank details (E1EDK28)
        if (invoice.paymentMeans() != null && invoice.paymentMeans().bankAccount() != null
                && invoice.paymentMeans().bankAccount().iban() != null) {
            BankAccount bank = invoice.paymentMeans().bankAccount();
            Element k28 = appendSegment(doc, idoc, "E1EDK28");
            XmlHelper.append(doc, k28, "BRNUM", bank.bic());
            XmlHelper.append(doc, k28, "IBAN", bank.normalizedIban());
            XmlHelper.append(doc, k28, "ACNUM", bank.normalizedIban());
            XmlHelper.append(doc, k28, "ACNAM", bank.accountName());
            XmlHelper.append(doc, k28, "BNAME", bank.bankName());
        }

        // Header notes (E1EDKT1/E1EDKT2)
        if (!invoice.notes().isEmpty()) {
            Element kt1 = appendSegment(doc, idoc, "E1EDKT1");
            XmlHelper.append(doc, kt1, "TDID", "0001");
            for (String note : invoice.notes()) {
                Element kt2 = appendSegment(doc, kt1, "E1EDKT2");
                XmlHelper.append(doc, kt2, "TDLINE", note);
            }
        }

        // Line items (E1EDP01)
        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, diagnostics);
        int idx = 1;
        for (LineItem item : lines) {
            Element p01 = appendSegment(doc, idoc, "E1EDP01");
            XmlHelper.append(doc, p01, "POSEX", CodecUtils.nonBlankOrDefault(item.id(), String.format("%06d", idx++ * 10)));
            XmlHelper.append(doc, p01, "MENGE", CodecUtils.formatQuantity(item.quantity()));
            XmlHelper.append(doc, p01, "MENEE", item.unitCode());
            XmlHelper.append(doc, p01, "NETWR", CodecUtils.formatAmount(item.lineExtensionAmount()));

            if (invoice.orderReference() != null || item.orderLineReference() != null) {
                Element p02 = appendSegment(doc, p01, "E1EDP02");
                XmlHelper.append(doc, p02, "QUALF", "001");
                XmlHelper.append(doc, p02, "BELNR", invoice.orderReference());
                XmlHelper.append(doc, p02, "ZEILE", item.orderLineReference());
            }

            // E1EDP19 QUALF 002 IDTNR is the seller's article number. Only
            // write it when the source actually has one — never fabricate it
            // from the line id. The segment still carries the item name
            // (KTEXT) so the name survives the round-trip.
            Element p19Seller = appendSegment(doc, p01, "E1EDP19");
            XmlHelper.append(doc, p19Seller, "QUALF", "002");
            if (item.sellerItemId() != null && !item.sellerItemId().isBlank()) {
                XmlHelper.append(doc, p19Seller, "IDTNR", item.sellerItemId());
            }
            XmlHelper.append(doc, p19Seller, "KTEXT", CodecUtils.nonBlankOrDefault(item.name(), "Item"));

            if (item.buyerItemId() != null) {
                Element p19Buyer = appendSegment(doc, p01, "E1EDP19");
                XmlHelper.append(doc, p19Buyer, "QUALF", "001");
                XmlHelper.append(doc, p19Buyer, "IDTNR", item.buyerItemId());
            }
            if (item.standardItemId() != null) {
                Element p19Ean = appendSegment(doc, p01, "E1EDP19");
                XmlHelper.append(doc, p19Ean, "QUALF", "003");
                XmlHelper.append(doc, p19Ean, "IDTNR", item.standardItemId());
            }

            if (item.unitPrice() != null) {
                Element p26Unit = appendSegment(doc, p01, "E1EDP26");
                XmlHelper.append(doc, p26Unit, "QUALF", "001");
                XmlHelper.append(doc, p26Unit, "BETRG", CodecUtils.formatAmount(item.unitPrice()));
            }
            Element p26Net = appendSegment(doc, p01, "E1EDP26");
            XmlHelper.append(doc, p26Net, "QUALF", "003");
            XmlHelper.append(doc, p26Net, "BETRG", CodecUtils.formatAmount(item.lineExtensionAmount()));

            if (item.taxRatePercent() != null) {
                Element p04 = appendSegment(doc, p01, "E1EDP04");
                XmlHelper.append(doc, p04, "MWSKZ", item.taxCategory().code());
                XmlHelper.append(doc, p04, "MSATZ", CodecUtils.formatRate(item.taxRatePercent()));
            }
        }

        // Summaries (E1EDS01)
        appendSummary(doc, idoc, "001", String.valueOf(lines.size()), null);
        appendSummary(doc, idoc, "010", CodecUtils.formatAmount(CodecUtils.effectiveTaxExclusiveAmount(invoice)), currency);
        appendSummary(doc, idoc, "005", CodecUtils.formatAmount(CodecUtils.effectiveTaxTotalAmount(invoice)), currency);
        appendSummary(doc, idoc, "011", CodecUtils.formatAmount(CodecUtils.effectivePayableAmount(invoice)), currency);

        return new SerializeResult(XmlHelper.toPrettyXmlBytes(doc), "application/xml", "xml", diagnostics);
    }

    private Party parsePartner(Element ka1, String vatId) {
        String name = XmlHelper.text(ka1, "NAME1");
        String partn = XmlHelper.text(ka1, "PARTN");
        PostalAddress addr = new PostalAddress(
                XmlHelper.text(ka1, "STRAS"),
                null, null,
                XmlHelper.text(ka1, "PSTLZ"),
                XmlHelper.text(ka1, "ORT01"),
                XmlHelper.text(ka1, "REGIO"),
                XmlHelper.text(ka1, "LAND1")
        );
        Contact contact = new Contact(XmlHelper.text(ka1, "BNAME"), XmlHelper.text(ka1, "TELF1"), null);
        List<TaxRegistration> taxes = vatId != null ? List.of(TaxRegistration.vat(vatId)) : List.of();
        return new Party(name, null, partn, null, taxes, addr.isEmpty() ? null : addr, contact.isEmpty() ? null : contact);
    }

    private void writePartner(Document doc, Element idoc, String parvw, Party party) {
        if (party == null) {
            return;
        }
        Element ka1 = appendSegment(doc, idoc, "E1EDKA1");
        XmlHelper.append(doc, ka1, "PARVW", parvw);
        XmlHelper.append(doc, ka1, "PARTN", party.partyId());
        XmlHelper.append(doc, ka1, "NAME1", party.name());
        if (party.address() != null && !party.address().isEmpty()) {
            XmlHelper.append(doc, ka1, "STRAS", party.address().fullStreetLine());
            XmlHelper.append(doc, ka1, "ORT01", party.address().city());
            XmlHelper.append(doc, ka1, "PSTLZ", party.address().postalCode());
            XmlHelper.append(doc, ka1, "LAND1", party.address().countryCode());
        }
        if (party.contact() != null) {
            XmlHelper.append(doc, ka1, "BNAME", party.contact().name());
            XmlHelper.append(doc, ka1, "TELF1", party.contact().phone());
        }
    }

    private Element appendSegment(Document doc, Element parent, String tag) {
        Element el = XmlHelper.appendEmpty(doc, parent, tag);
        el.setAttribute("SEGMENT", "1");
        return el;
    }

    private void appendRef(Document doc, Element idoc, String qualf, String belnr, LocalDate date) {
        Element k02 = appendSegment(doc, idoc, "E1EDK02");
        XmlHelper.append(doc, k02, "QUALF", qualf);
        XmlHelper.append(doc, k02, "BELNR", belnr);
        if (date != null) {
            XmlHelper.append(doc, k02, "DATUM", date.format(CodecUtils.BASIC_ISO_DATE));
        }
    }

    private void appendDate(Document doc, Element idoc, String iddat, LocalDate date) {
        Element k03 = appendSegment(doc, idoc, "E1EDK03");
        XmlHelper.append(doc, k03, "IDDAT", iddat);
        XmlHelper.append(doc, k03, "DATUM", date.format(CodecUtils.BASIC_ISO_DATE));
    }

    private void appendSummary(Document doc, Element idoc, String sumid, String summe, String currency) {
        Element s01 = appendSegment(doc, idoc, "E1EDS01");
        XmlHelper.append(doc, s01, "SUMID", sumid);
        XmlHelper.append(doc, s01, "SUMME", summe);
        XmlHelper.append(doc, s01, "WAERQ", currency);
    }
}
