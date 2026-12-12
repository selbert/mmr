package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.BankAccount;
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
import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.formats.entity.FormatCapability;
import io.einvoice.platform.formats.entity.FormatCodec;
import io.einvoice.platform.formats.entity.FormatDescriptor;
import io.einvoice.platform.formats.entity.FormatId;
import io.einvoice.platform.conversion.entity.ParseResult;
import io.einvoice.platform.conversion.entity.SerializeResult;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * UN/EDIFACT INVOIC codec supporting D:96A:UN, D:01B:UN, and EANCOM variants.
 */
@ApplicationScoped
public class UnEdifactInvoicCodec implements FormatCodec {

    private static final DateTimeFormatter UNB_DATE = DateTimeFormatter.ofPattern("yyMMdd");

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.UNEDIFACT_INVOIC,
            "UN/EDIFACT INVOIC",
            "D:96A:UN / D:01B:UN",
            "UN/EDIFACT INVOIC EDI message (UNA/UNB/UNH/BGM/DTM/NAD/CUX/PAT/FII/LIN/IMD/QTY/MOA/PRI/TAX/UNS/UNT/UNZ).",
            "application/edifact",
            List.of("application/edifact", "text/plain"),
            "edi",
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
                    FormatCapability.CONTRACT_REFERENCE,
                    FormatCapability.DESPATCH_ADVICE_REFERENCE,
                    FormatCapability.TAX_POINT_DATE,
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
        if (rawContent == null || rawContent.length < 10) {
            return DetectionResult.noMatch(FormatId.UNEDIFACT_INVOIC);
        }
        String text = new String(rawContent, StandardCharsets.UTF_8).stripLeading();
        if (text.startsWith("<")) {
            return DetectionResult.noMatch(FormatId.UNEDIFACT_INVOIC);
        }
        boolean hasEnvelope = text.startsWith("UNA") || text.startsWith("UNB+") || text.startsWith("UNH+");
        if (!hasEnvelope) {
            return DetectionResult.noMatch(FormatId.UNEDIFACT_INVOIC);
        }
        if (text.contains("INVOIC:")) {
            String version = extractEdifactVersion(text);
            return new DetectionResult(FormatId.UNEDIFACT_INVOIC, DocumentType.INVOICE, 0.98, version,
                    "Matched UN/EDIFACT interchange containing INVOIC message (" + version + ")");
        }
        if (text.contains("BGM+380") || text.contains("BGM+381")) {
            return new DetectionResult(FormatId.UNEDIFACT_INVOIC, DocumentType.INVOICE, 0.85, "D:96A:UN",
                    "Matched UN/EDIFACT interchange with invoice BGM segment");
        }
        return DetectionResult.noMatch(FormatId.UNEDIFACT_INVOIC);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        String text = new String(rawContent, StandardCharsets.UTF_8).stripLeading();
        char compSep = ':';
        char elemSep = '+';
        char releaseChar = '?';
        char segTerm = '\'';

        if (text.startsWith("UNA") && text.length() >= 9) {
            compSep = text.charAt(3);
            elemSep = text.charAt(4);
            releaseChar = text.charAt(6);
            segTerm = text.charAt(8);
            text = text.substring(9);
        }

        List<String> segments = splitEscaped(text, segTerm, releaseChar);
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();

        String detectedVersion = "D:96A:UN";
        int messageCount = 0;
        int bgmCount = 0;
        boolean seenBgm = false;
        boolean inSummary = false;
        boolean inLineSection = false;
        String activeNadRole = null;

        // Mutable party holders so RFF+VA after NAD can attach VAT ID to the right party
        Party seller = null;
        Party buyer = null;
        Party delivery = null;
        String paymentRef = null;
        BankAccount bankAccount = null;
        LocalDate dueDate = null;
        LocalDate issueDate = null;
        String paymentTermsDesc = null;

        // Line item accumulator
        LineAccum currentLine = null;
        List<LineItem> lines = new ArrayList<>();

        // Summary accumulators
        BigDecimal netTotal = null;
        BigDecimal taxTotal = null;
        BigDecimal grossTotal = null;
        BigDecimal pendingTaxRate = null;
        TaxCategory pendingTaxCat = TaxCategory.STANDARD;
        BigDecimal pendingTaxBasis = null;
        BigDecimal pendingTaxAmount = null;
        List<TaxSubtotal> taxSubtotals = new ArrayList<>();
        List<AllowanceCharge> docAllowances = new ArrayList<>();
        AlcAccum pendingAlc = null;

        for (String rawSeg : segments) {
            String seg = rawSeg.replace("\r", "").replace("\n", "").trim();
            if (seg.isEmpty()) {
                continue;
            }
            List<String> elems = splitEscaped(seg, elemSep, releaseChar);
            if (elems.isEmpty()) {
                continue;
            }
            String tag = elems.getFirst().trim();

            switch (tag) {
                case "UNH" -> {
                    messageCount++;
                    if (messageCount > 1) {
                        throw new ConversionException(422, "EDIFACT_MULTIPLE_MESSAGES",
                                "UN/EDIFACT interchange contains more than one message; "
                                        + "only single-message INVOIC interchanges are supported.");
                    }
                    if (elems.size() > 2) {
                        List<String> msgId = splitEscaped(elems.get(2), compSep, releaseChar);
                        if (msgId.size() >= 4) {
                            detectedVersion = msgId.get(1) + ":" + msgId.get(2) + ":" + msgId.get(3);
                        }
                    }
                }
                case "BGM" -> {
                    bgmCount++;
                    if (bgmCount > 1) {
                        throw new ConversionException(422, "EDIFACT_MULTIPLE_MESSAGES",
                                "UN/EDIFACT interchange contains more than one INVOIC document; "
                                        + "only single-message INVOIC interchanges are supported.");
                    }
                    seenBgm = true;
                    String typeCode = firstComp(elems, 1, compSep, releaseChar);
                    builder.typeCode(CodecUtils.parseTypeCode(typeCode, diagnostics));
                    if (elems.size() > 2) {
                        builder.documentNumber(unescape(elems.get(2), releaseChar));
                    }
                }
                case "DTM" -> {
                    if (elems.size() > 1) {
                        List<String> comps = splitEscaped(elems.get(1), compSep, releaseChar);
                        String qual = comps.size() > 0 ? comps.get(0) : "";
                        String val = comps.size() > 1 ? comps.get(1) : "";
                        String format = comps.size() > 2 ? comps.get(2).trim() : "";
                        LocalDate date = parseDtmDate(val, format);
                        if (date == null && !val.isBlank()
                                && ("137".equals(qual) || "13".equals(qual) || "35".equals(qual))) {
                            diagnostics.add(ConversionDiagnostic.warning("EDIFACT_DTM_FORMAT_UNSUPPORTED",
                                    "DTM+" + qual,
                                    "DTM date '" + val + "' with format code '" + format
                                            + "' could not be parsed; the date will be omitted."));
                        }
                        if (date != null) {
                            switch (qual) {
                                case "137" -> {
                                    issueDate = date;
                                    builder.issueDate(date);
                                }
                                case "13" -> {
                                    dueDate = date;
                                    builder.dueDate(date);
                                }
                                case "35" -> builder.taxPointDate(date);
                                default -> { }
                            }
                        }
                    }
                }
                case "FTX" -> {
                    if (elems.size() > 4) {
                        String note = unescape(elems.get(4).replace(String.valueOf(compSep), " "), releaseChar).trim();
                        if (!note.isBlank()) {
                            builder.addNote(note);
                        }
                    }
                }
                case "NAD" -> {
                    activeNadRole = elems.size() > 1 ? elems.get(1).trim() : null;
                    String partyId = firstComp(elems, 2, compSep, releaseChar);
                    String name = firstComp(elems, 4, compSep, releaseChar);
                    String street = firstComp(elems, 5, compSep, releaseChar);
                    String city = elems.size() > 6 ? unescape(elems.get(6), releaseChar) : null;
                    String subdiv = elems.size() > 7 ? unescape(elems.get(7), releaseChar) : null;
                    String zip = elems.size() > 8 ? unescape(elems.get(8), releaseChar) : null;
                    String country = elems.size() > 9 ? unescape(elems.get(9), releaseChar) : null;
                    PostalAddress addr = new PostalAddress(street, null, null, zip, city, subdiv, country);
                    Party p = new Party(name, null, partyId, null, List.of(), addr.isEmpty() ? null : addr, null);
                    if ("SU".equals(activeNadRole) || "SE".equals(activeNadRole) || "II".equals(activeNadRole)) {
                        seller = p;
                    } else if ("BY".equals(activeNadRole) || "IV".equals(activeNadRole)) {
                        buyer = p;
                    } else if ("DP".equals(activeNadRole)) {
                        delivery = p;
                    }
                }
                case "RFF" -> {
                    if (elems.size() > 1) {
                        List<String> comps = splitEscaped(elems.get(1), compSep, releaseChar);
                        String qual = comps.size() > 0 ? comps.get(0) : "";
                        String val = comps.size() > 1 ? unescape(comps.get(1), releaseChar) : null;
                        if (val != null && !val.isBlank()) {
                            if (inLineSection && currentLine != null && "ON".equals(qual)) {
                                currentLine.orderLineRef = comps.size() > 2 ? comps.get(2) : val;
                            } else {
                                switch (qual) {
                                    case "ON" -> builder.orderReference(val);
                                    case "CR" -> builder.buyerReference(val);
                                    case "CT" -> builder.contractReference(val);
                                    case "DQ" -> builder.despatchAdviceReference(val);
                                    case "PQ" -> paymentRef = val;
                                    case "VA" -> {
                                        if (("SU".equals(activeNadRole) || "SE".equals(activeNadRole)) && seller != null) {
                                            seller = withVat(seller, val);
                                        } else if (("BY".equals(activeNadRole) || "IV".equals(activeNadRole)) && buyer != null) {
                                            buyer = withVat(buyer, val);
                                        }
                                    }
                                    default -> { }
                                }
                            }
                        }
                    }
                }
                case "CUX" -> {
                    if (elems.size() > 1) {
                        List<String> comps = splitEscaped(elems.get(1), compSep, releaseChar);
                        if (comps.size() > 1 && !comps.get(1).isBlank()) {
                            builder.currencyCode(comps.get(1).trim().toUpperCase());
                        }
                    }
                }
                case "PAT" -> {
                    if (elems.size() > 3) {
                        List<String> comps = splitEscaped(elems.get(3), compSep, releaseChar);
                        if (!comps.isEmpty()) {
                            paymentTermsDesc = unescape(comps.getLast(), releaseChar);
                        }
                    }
                }
                case "FII" -> {
                    // FII+BF+CH9300762011623852957:AccountName+BIC:::BankName
                    if (elems.size() > 2 && "BF".equals(elems.get(1))) {
                        List<String> acc = splitEscaped(elems.get(2), compSep, releaseChar);
                        String iban = acc.size() > 0 ? unescape(acc.get(0), releaseChar) : null;
                        String accName = acc.size() > 1 ? unescape(acc.get(1), releaseChar) : null;
                        String bic = elems.size() > 3 ? firstComp(elems, 3, compSep, releaseChar) : null;
                        if (iban != null && !iban.isBlank()) {
                            bankAccount = new BankAccount(iban, bic, accName, null);
                        }
                    }
                }
                case "LIN" -> {
                    if (pendingAlc != null) {
                        flushAlc(pendingAlc, docAllowances, null, diagnostics);
                        pendingAlc = null;
                    }
                    inLineSection = true;
                    activeNadRole = null;
                    if (currentLine != null) {
                        lines.add(currentLine.toLineItem(diagnostics));
                    }
                    currentLine = new LineAccum();
                    currentLine.id = elems.size() > 1 ? unescape(elems.get(1), releaseChar) : String.valueOf(lines.size() + 1);
                    if (elems.size() > 3) {
                        List<String> itemId = splitEscaped(elems.get(3), compSep, releaseChar);
                        if (!itemId.isEmpty() && !itemId.get(0).isBlank()) {
                            currentLine.standardId = unescape(itemId.get(0), releaseChar);
                        }
                    }
                }
                case "PIA" -> {
                    if (currentLine != null && elems.size() > 2) {
                        List<String> idComps = splitEscaped(elems.get(2), compSep, releaseChar);
                        String code = idComps.size() > 0 ? unescape(idComps.get(0), releaseChar) : null;
                        String type = idComps.size() > 1 ? idComps.get(1) : "SA";
                        if ("BP".equals(type) || "IN".equals(type)) {
                            currentLine.buyerId = code;
                        } else if ("EN".equals(type) || "SRV".equals(type)) {
                            currentLine.standardId = code;
                        } else {
                            currentLine.sellerId = code;
                        }
                    }
                }
                case "IMD" -> {
                    if (currentLine != null && elems.size() > 3) {
                        List<String> descComps = splitEscaped(elems.get(3), compSep, releaseChar);
                        String textVal = descComps.size() >= 4 ? unescape(descComps.get(3), releaseChar)
                                : unescape(descComps.getLast(), releaseChar);
                        if (currentLine.name == null) {
                            currentLine.name = textVal;
                        } else {
                            currentLine.description = textVal;
                        }
                    }
                }
                case "QTY" -> {
                    if (currentLine != null && elems.size() > 1) {
                        List<String> q = splitEscaped(elems.get(1), compSep, releaseChar);
                        if (q.size() >= 2 && ("47".equals(q.get(0)) || "12".equals(q.get(0)))) {
                            currentLine.quantity = CodecUtils.parseDecimal(q.get(1));
                            if (q.size() >= 3 && !q.get(2).isBlank()) {
                                currentLine.unitCode = q.get(2);
                            }
                        }
                    }
                }
                case "PRI" -> {
                    if (currentLine != null && elems.size() > 1) {
                        List<String> p = splitEscaped(elems.get(1), compSep, releaseChar);
                        if (p.size() >= 2) {
                            String priceQual = p.get(0).trim();
                            BigDecimal price = CodecUtils.parseDecimal(p.get(1));
                            switch (priceQual) {
                                case "AAA" -> currentLine.unitPrice = price;
                                case "AAB" -> currentLine.grossUnitPrice = price;
                                default -> diagnostics.add(ConversionDiagnostic.warning(
                                        "EDIFACT_PRICE_QUALIFIER_IGNORED",
                                        "lineItems[" + lines.size() + "].unitPrice",
                                        "PRI qualifier '" + priceQual + "' is not a net (AAA) or gross (AAB) "
                                                + "price; the price will be ignored."));
                            }
                        }
                    }
                }
                case "UNS" -> {
                    if (pendingAlc != null) {
                        flushAlc(pendingAlc, docAllowances, currentLine, diagnostics);
                        pendingAlc = null;
                    }
                    if (currentLine != null) {
                        lines.add(currentLine.toLineItem(diagnostics));
                        currentLine = null;
                    }
                    inLineSection = false;
                    inSummary = true;
                }
                case "TAX" -> {
                    BigDecimal rate = null;
                    TaxCategory cat = TaxCategory.STANDARD;
                    if (elems.size() > 5) {
                        List<String> rateComps = splitEscaped(elems.get(5), compSep, releaseChar);
                        if (rateComps.size() >= 4) {
                            rate = CodecUtils.parseDecimal(rateComps.get(3));
                        }
                    }
                    if (elems.size() > 6 && !elems.get(6).isBlank()) {
                        cat = CodecUtils.parseTaxCategory(elems.get(6), diagnostics,
                                inLineSection && currentLine != null
                                        ? "lineItems[" + lines.size() + "].taxCategory"
                                        : "taxSubtotals[" + taxSubtotals.size() + "].category");
                    } else if (rate != null && rate.compareTo(BigDecimal.ZERO) == 0) {
                        cat = TaxCategory.ZERO_RATED;
                    }
                    if (inLineSection && currentLine != null) {
                        currentLine.taxCategory = cat;
                        currentLine.taxRate = rate;
                    } else if (inSummary) {
                        if (pendingTaxRate != null && (pendingTaxBasis != null || pendingTaxAmount != null)) {
                            taxSubtotals.add(new TaxSubtotal(pendingTaxBasis, pendingTaxAmount, pendingTaxCat, pendingTaxRate, null));
                        }
                        pendingTaxRate = rate;
                        pendingTaxCat = cat;
                        pendingTaxBasis = null;
                        pendingTaxAmount = null;
                    }
                }
                case "ALC" -> {
                    if (pendingAlc != null) {
                        flushAlc(pendingAlc, docAllowances, currentLine, diagnostics);
                    }
                    pendingAlc = new AlcAccum();
                    pendingAlc.charge = elems.size() > 1 && "C".equals(elems.get(1).trim());
                    pendingAlc.reasonCode = firstComp(elems, 5, compSep, releaseChar);
                }
                case "PCD" -> {
                    if (pendingAlc != null && elems.size() > 1) {
                        List<String> pcd = splitEscaped(elems.get(1), compSep, releaseChar);
                        if (pcd.size() >= 2 && "3".equals(pcd.get(0).trim())) {
                            pendingAlc.percent = CodecUtils.parseDecimal(pcd.get(1));
                        }
                    }
                }
                case "MOA" -> {
                    if (elems.size() > 1) {
                        List<String> m = splitEscaped(elems.get(1), compSep, releaseChar);
                        String qual = m.size() > 0 ? m.get(0) : "";
                        BigDecimal amt = m.size() > 1 ? CodecUtils.parseDecimal(m.get(1)) : null;
                        if (pendingAlc != null && ("204".equals(qual) || "8".equals(qual) || "131".equals(qual))) {
                            pendingAlc.amount = amt;
                            flushAlc(pendingAlc, docAllowances, currentLine, diagnostics);
                            pendingAlc = null;
                        } else if (inLineSection && currentLine != null) {
                            if ("203".equals(qual) || "66".equals(qual)) {
                                currentLine.lineAmount = amt;
                            }
                        } else if (inSummary) {
                            switch (qual) {
                                case "79" -> netTotal = amt;
                                case "125" -> {
                                    if (pendingTaxRate != null) {
                                        pendingTaxBasis = amt;
                                    } else if (netTotal == null) {
                                        netTotal = amt;
                                    }
                                }
                                case "124", "176" -> {
                                    if (pendingTaxRate != null) {
                                        pendingTaxAmount = amt;
                                    } else {
                                        taxTotal = amt;
                                    }
                                }
                                case "77", "86", "9" -> {
                                    if (grossTotal == null || "9".equals(qual) || "77".equals(qual)) {
                                        grossTotal = amt;
                                    }
                                }
                                default -> { }
                            }
                        } else {
                            // Header MOA (before the detail section): keep as
                            // fallback totals; summary MOA values overwrite them.
                            switch (qual) {
                                case "79", "125" -> { if (netTotal == null) netTotal = amt; }
                                case "124", "176" -> { if (taxTotal == null) taxTotal = amt; }
                                case "77", "86", "9" -> { if (grossTotal == null) grossTotal = amt; }
                                default -> { }
                            }
                        }
                    }
                }
                default -> { }
            }
        }

        if (pendingAlc != null) {
            flushAlc(pendingAlc, docAllowances, currentLine, diagnostics);
            pendingAlc = null;
        }
        if (currentLine != null) {
            lines.add(currentLine.toLineItem(diagnostics));
        }
        if (pendingTaxRate != null && (pendingTaxBasis != null || pendingTaxAmount != null)) {
            taxSubtotals.add(new TaxSubtotal(pendingTaxBasis, pendingTaxAmount, pendingTaxCat, pendingTaxRate, null));
        }

        builder.seller(seller);
        builder.buyer(buyer);
        builder.deliveryParty(delivery);
        if (bankAccount != null || paymentRef != null) {
            builder.paymentMeans(new PaymentMeans(PaymentMeans.CODE_CREDIT_TRANSFER, paymentRef,
                    SwissQrReferenceUtils.inferReferenceType(paymentRef),
                    bankAccount, null));
        }
        if (dueDate != null || paymentTermsDesc != null) {
            // No explicit day count in EDIFACT PAT usage: derive net days from issue to due date.
            builder.paymentTerms(new PaymentTerms(paymentTermsDesc, dueDate,
                    CodecUtils.netDaysBetween(issueDate, dueDate), null, null));
        }
        builder.lineItems(lines);
        builder.taxSubtotals(taxSubtotals);
        builder.allowancesCharges(docAllowances);

        if (taxTotal == null && taxSubtotals.stream().anyMatch(ts -> ts.taxAmount() != null)) {
            taxTotal = taxSubtotals.stream()
                    .map(TaxSubtotal::taxAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        BigDecimal allowanceTotal = sumAllowances(docAllowances, false);
        BigDecimal chargeTotal = sumAllowances(docAllowances, true);
        builder.totals(new MonetaryTotals(
                netTotal, allowanceTotal, chargeTotal, netTotal, taxTotal, grossTotal, null, null, grossTotal
        ));

        if (!seenBgm) {
            builder.typeCode(CodecUtils.parseTypeCode(null, diagnostics));
        }
        CanonicalInvoice parsed = builder.build();
        CodecUtils.warnOnMissingParsedValues(parsed, diagnostics);
        return new ParseResult<>(parsed, detectedVersion, diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("UN/EDIFACT INVOIC codec currently supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CodecUtils.warnOnMissingValuesToSerialize(invoice, diagnostics, "EUR");
        // Line allowances/charges are serialized as ALC segments, so no
        // LOSS_LINE_ALLOWANCES_CHARGES warning is emitted for EDIFACT.
        if (invoice.seller() == null || invoice.seller().partyId() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "seller.partyId", "\"SENDER\"");
        }
        if (invoice.buyer() == null || invoice.buyer().partyId() == null) {
            CodecUtils.warnDefaultedIdentity(diagnostics, null, "buyer.partyId", "\"RECEIVER\"");
        }
        StringBuilder edi = new StringBuilder();

        LocalDate issueDate = invoice.issueDate() != null ? invoice.issueDate() : LocalDate.now();
        String currency = CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "EUR");
        String docNum = CodecUtils.nonBlankOrDefault(invoice.documentNumber(), "INV-UNKNOWN");
        String senderId = invoice.seller() != null && invoice.seller().partyId() != null
                ? escape(invoice.seller().partyId()) : "SENDER";
        String receiverId = invoice.buyer() != null && invoice.buyer().partyId() != null
                ? escape(invoice.buyer().partyId()) : "RECEIVER";

        // Service String Advice & Interchange Header
        edi.append("UNA:+.? '\n");
        edi.append("UNB+UNOC:3+").append(senderId).append("+").append(receiverId)
                .append("+").append(issueDate.format(UNB_DATE)).append(":1200+1'\n");

        List<String> msgSegments = new ArrayList<>();
        msgSegments.add("UNH+1+INVOIC:D:96A:UN'");
        msgSegments.add("BGM+" + invoice.typeCode().unCode() + "+" + escape(docNum) + "+9'");
        msgSegments.add("DTM+137:" + issueDate.format(CodecUtils.BASIC_ISO_DATE) + ":102'");
        if (invoice.taxPointDate() != null) {
            msgSegments.add("DTM+35:" + invoice.taxPointDate().format(CodecUtils.BASIC_ISO_DATE) + ":102'");
        }
        for (String note : invoice.notes()) {
            msgSegments.add("FTX+AAI+++" + escape(note) + "'");
        }

        if (invoice.orderReference() != null) {
            msgSegments.add("RFF+ON:" + escape(invoice.orderReference()) + "'");
        }
        if (invoice.buyerReference() != null) {
            msgSegments.add("RFF+CR:" + escape(invoice.buyerReference()) + "'");
        }
        if (invoice.contractReference() != null) {
            msgSegments.add("RFF+CT:" + escape(invoice.contractReference()) + "'");
        }
        if (invoice.despatchAdviceReference() != null) {
            msgSegments.add("RFF+DQ:" + escape(invoice.despatchAdviceReference()) + "'");
        }
        if (invoice.paymentMeans() != null && invoice.paymentMeans().paymentReference() != null) {
            msgSegments.add("RFF+PQ:" + escape(invoice.paymentMeans().paymentReference()) + "'");
        }

        appendNad(msgSegments, "SU", invoice.seller());
        appendNad(msgSegments, "BY", invoice.buyer());
        if (invoice.deliveryParty() != null) {
            appendNad(msgSegments, "DP", invoice.deliveryParty());
        }

        msgSegments.add("CUX+2:" + escape(currency) + ":4'");

        LocalDate dueDate = invoice.dueDate() != null ? invoice.dueDate()
                : (invoice.paymentTerms() != null ? invoice.paymentTerms().dueDate() : null);
        if (dueDate == null && invoice.paymentTerms() != null && invoice.paymentTerms().netDays() != null) {
            // Only net days are known: the due date carries them, so derive it from the issue date.
            dueDate = issueDate.plusDays(invoice.paymentTerms().netDays());
        }
        if (dueDate != null || (invoice.paymentTerms() != null && invoice.paymentTerms().description() != null)) {
            String desc = invoice.paymentTerms() != null && invoice.paymentTerms().description() != null
                    ? "++" + escape(invoice.paymentTerms().description()) : "";
            msgSegments.add("PAT+1" + desc + "'");
            if (dueDate != null) {
                msgSegments.add("DTM+13:" + dueDate.format(CodecUtils.BASIC_ISO_DATE) + ":102'");
            }
        }
        if (invoice.paymentTerms() != null) {
            // This codec's PAT usage carries a free-text description and a due date only;
            // a cash discount cannot be expressed, so warn instead of dropping it silently.
            if (invoice.paymentTerms().discountPercent() != null) {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DISCOUNT",
                        "paymentTerms.discountPercent",
                        "UN/EDIFACT INVOIC PAT segment does not carry a cash-discount percentage; "
                                + invoice.paymentTerms().discountPercent()
                                + "% discount will be omitted."));
            }
            if (invoice.paymentTerms().discountDays() != null) {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DISCOUNT",
                        "paymentTerms.discountDays",
                        "UN/EDIFACT INVOIC PAT segment does not carry a cash-discount period; "
                                + invoice.paymentTerms().discountDays()
                                + " discount day(s) will be omitted."));
            }
        }

        if (invoice.paymentMeans() != null && invoice.paymentMeans().bankAccount() != null
                && invoice.paymentMeans().bankAccount().iban() != null) {
            BankAccount bank = invoice.paymentMeans().bankAccount();
            StringBuilder fii = new StringBuilder("FII+BF+").append(escape(bank.normalizedIban()));
            if (bank.accountName() != null) {
                fii.append(':').append(escape(bank.accountName()));
            }
            if (bank.bic() != null) {
                fii.append('+').append(escape(bank.bic()));
            }
            fii.append('\'');
            msgSegments.add(fii.toString());
        }

        for (AllowanceCharge ac : invoice.allowancesCharges()) {
            appendAlc(msgSegments, ac);
        }

        List<LineItem> lines = CodecUtils.effectiveLineItems(invoice, diagnostics);
        int idx = 1;
        for (LineItem item : lines) {
            String lineId = CodecUtils.nonBlankOrDefault(item.id(), String.valueOf(idx++));
            String lin = item.standardItemId() != null
                    ? "LIN+" + escape(lineId) + "++" + escape(item.standardItemId()) + ":EN'"
                    : "LIN+" + escape(lineId) + "'";
            msgSegments.add(lin);
            if (item.sellerItemId() != null) {
                msgSegments.add("PIA+1+" + escape(item.sellerItemId()) + ":SA'");
            }
            if (item.buyerItemId() != null) {
                msgSegments.add("PIA+1+" + escape(item.buyerItemId()) + ":BP'");
            }
            msgSegments.add("IMD+F++:::" + escape(CodecUtils.nonBlankOrDefault(item.name(), "Item")) + "'");
            msgSegments.add("QTY+47:" + CodecUtils.formatQuantity(item.quantity()) + ":" + escape(item.unitCode()) + "'");
            msgSegments.add("MOA+203:" + CodecUtils.formatAmount(item.lineExtensionAmount()) + "'");
            BigDecimal price = item.unitPrice() != null ? item.unitPrice() : item.lineExtensionAmount();
            msgSegments.add("PRI+AAA:" + CodecUtils.formatAmount(price) + "'");
            for (AllowanceCharge ac : item.allowancesCharges()) {
                appendAlc(msgSegments, ac);
            }
            if (item.orderLineReference() != null) {
                msgSegments.add("RFF+ON:" + escape(CodecUtils.nonBlankOrDefault(invoice.orderReference(), ""))
                        + ":" + escape(item.orderLineReference()) + "'");
            }
            msgSegments.add("TAX+7+VAT+++:::" + CodecUtils.formatRate(item.taxRatePercent())
                    + "+" + item.taxCategory().code() + "'");
        }

        // Summary Section
        msgSegments.add("UNS+S'");
        msgSegments.add("MOA+79:" + CodecUtils.formatAmount(CodecUtils.effectiveTaxExclusiveAmount(invoice)) + "'");
        msgSegments.add("MOA+176:" + CodecUtils.formatAmount(CodecUtils.effectiveTaxTotalAmount(invoice)) + "'");
        msgSegments.add("MOA+77:" + CodecUtils.formatAmount(CodecUtils.effectiveTaxInclusiveAmount(invoice)) + "'");
        msgSegments.add("MOA+9:" + CodecUtils.formatAmount(CodecUtils.effectivePayableAmount(invoice)) + "'");

        List<TaxSubtotal> taxSubtotals = CodecUtils.effectiveTaxSubtotals(invoice, diagnostics);
        for (int i = 0; i < taxSubtotals.size(); i++) {
            TaxSubtotal ts = taxSubtotals.get(i);
            msgSegments.add("TAX+7+VAT+++:::" + CodecUtils.formatRate(ts.ratePercent()) + "+"
                    + CodecUtils.taxCategoryCodeOrDefault(ts, diagnostics, i) + "'");
            msgSegments.add("MOA+125:" + CodecUtils.formatAmount(ts.taxableAmount()) + "'");
            msgSegments.add("MOA+124:" + CodecUtils.formatAmount(ts.taxAmount()) + "'");
        }

        // UNT count includes UNH and UNT itself
        int segmentCount = msgSegments.size() + 1;
        msgSegments.add("UNT+" + segmentCount + "+1'");

        for (String seg : msgSegments) {
            edi.append(seg).append('\n');
        }
        edi.append("UNZ+1+1'\n");

        return new SerializeResult(edi.toString().getBytes(StandardCharsets.UTF_8), "application/edifact", "edi", diagnostics);
    }

    private static void appendAlc(List<String> segments, AllowanceCharge ac) {
        StringBuilder alc = new StringBuilder("ALC+").append(ac.chargeIndicator() ? "C" : "A");
        if (ac.reasonCode() != null) {
            alc.append("++++").append(escape(ac.reasonCode()));
        }
        segments.add(alc.append('\'').toString());
        if (ac.multiplierPercent() != null) {
            segments.add("PCD+3:" + CodecUtils.formatRate(ac.multiplierPercent()) + "'");
        }
        if (ac.amount() != null) {
            segments.add("MOA+" + (ac.chargeIndicator() ? "8" : "204") + ":"
                    + CodecUtils.formatAmount(ac.amount()) + "'");
        }
    }

    private static void flushAlc(AlcAccum alc, List<AllowanceCharge> docAllowances,
                                 LineAccum currentLine, List<ConversionDiagnostic> diagnostics) {
        if (alc.amount == null && alc.percent == null) {
            diagnostics.add(ConversionDiagnostic.warning("EDIFACT_ALLOWANCE_CHARGE_WITHOUT_AMOUNT",
                    "allowancesCharges",
                    "ALC segment without a following MOA amount or PCD percentage; "
                            + "the allowance/charge will be omitted."));
            return;
        }
        AllowanceCharge ac = new AllowanceCharge(alc.charge, null, alc.reasonCode,
                alc.amount, null, alc.percent, null, null);
        if (currentLine != null) {
            currentLine.allowances.add(ac);
        } else {
            docAllowances.add(ac);
        }
    }

    private static BigDecimal sumAllowances(List<AllowanceCharge> allowances, boolean charge) {
        BigDecimal sum = null;
        for (AllowanceCharge ac : allowances) {
            if (ac.chargeIndicator() == charge && ac.amount() != null) {
                sum = sum == null ? ac.amount() : sum.add(ac.amount());
            }
        }
        return sum;
    }

    /** EDIFACT DTM format codes (DE 2379): 101 YYMMDD, 102 CCYYMMDD, 201 YYMMDDHHMM, 203 CCYYMMDDHHMM, 204 CCYYMMDDHHMMSS. */
    private static LocalDate parseDtmDate(String value, String format) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        try {
            return switch (format) {
                case "101", "201" -> v.length() >= 6 ? CodecUtils.parseFlexibleDate(v.substring(0, 6)) : null;
                case "102", "203", "204" -> v.length() >= 8
                        ? LocalDate.parse(v.substring(0, 8), CodecUtils.BASIC_ISO_DATE) : null;
                case "" -> CodecUtils.parseFlexibleDate(v);
                default -> null;
            };
        } catch (DateTimeException e) {
            return null;
        }
    }

    private void appendNad(List<String> segments, String role, Party party) {
        if (party == null) {
            return;
        }
        PostalAddress a = party.address();
        StringBuilder sb = new StringBuilder("NAD+").append(role).append('+');
        if (party.partyId() != null) {
            sb.append(escape(party.partyId()));
        }
        sb.append("++");
        if (party.name() != null) {
            sb.append(escape(party.name()));
        }
        sb.append('+');
        if (a != null && !a.fullStreetLine().isBlank()) {
            sb.append(escape(a.fullStreetLine()));
        }
        sb.append('+');
        if (a != null && a.city() != null) {
            sb.append(escape(a.city()));
        }
        sb.append('+');
        if (a != null && a.countrySubdivision() != null) {
            sb.append(escape(a.countrySubdivision()));
        }
        sb.append('+');
        if (a != null && a.postalCode() != null) {
            sb.append(escape(a.postalCode()));
        }
        sb.append('+');
        if (a != null && a.countryCode() != null) {
            sb.append(escape(a.countryCode().toUpperCase()));
        }
        sb.append('\'');
        segments.add(sb.toString());

        party.vatId().ifPresent(vat -> segments.add("RFF+VA:" + escape(vat) + "'"));
    }

    private static Party withVat(Party party, String vatId) {
        List<TaxRegistration> regs = new ArrayList<>(party.taxRegistrations());
        regs.add(TaxRegistration.vat(vatId));
        return new Party(party.name(), party.tradingName(), party.partyId(),
                party.electronicAddress(), regs, party.address(), party.contact());
    }

    private static String firstComp(List<String> elems, int index, char compSep, char releaseChar) {
        if (elems.size() <= index) {
            return null;
        }
        List<String> comps = splitEscaped(elems.get(index), compSep, releaseChar);
        if (comps.isEmpty()) {
            return null;
        }
        String val = unescape(comps.getFirst(), releaseChar).trim();
        return val.isEmpty() ? null : val;
    }

    private static List<String> splitEscaped(String input, char delimiter, char releaseChar) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (escaped) {
                current.append(releaseChar).append(c);
                escaped = false;
            } else if (c == releaseChar) {
                escaped = true;
            } else if (c == delimiter) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (escaped) {
            current.append(releaseChar);
        }
        parts.add(current.toString());
        return parts;
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("?", "??")
                .replace(":", "?:")
                .replace("+", "?+")
                .replace("'", "?'")
                .replace("\r", " ")
                .replace("\n", " ");
    }

    private static String unescape(String value, char releaseChar) {
        if (value == null || value.indexOf(releaseChar) < 0) {
            return value == null ? "" : value;
        }
        StringBuilder sb = new StringBuilder(value.length());
        boolean escaped = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (escaped) {
                sb.append(c);
                escaped = false;
            } else if (c == releaseChar) {
                escaped = true;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String extractEdifactVersion(String text) {
        int idx = text.indexOf("INVOIC:");
        if (idx < 0) {
            return "D:96A:UN";
        }
        int end = text.indexOf('\'', idx);
        String slice = end > idx ? text.substring(idx + 7, end) : text.substring(idx + 7);
        int plus = slice.indexOf('+');
        if (plus > 0) {
            slice = slice.substring(0, plus);
        }
        return slice.isBlank() ? "D:96A:UN" : slice.trim();
    }

    private static final class AlcAccum {
        boolean charge;
        String reasonCode;
        BigDecimal amount;
        BigDecimal percent;
    }

    private static final class LineAccum {
        String id;
        String name;
        String description;
        BigDecimal quantity;
        String unitCode = "C62";
        BigDecimal unitPrice;
        BigDecimal grossUnitPrice;
        BigDecimal lineAmount;
        List<AllowanceCharge> allowances = new ArrayList<>();
        String sellerId;
        String buyerId;
        String standardId;
        TaxCategory taxCategory = TaxCategory.STANDARD;
        BigDecimal taxRate;
        String orderLineRef;

        LineItem toLineItem(List<ConversionDiagnostic> diagnostics) {
            BigDecimal qty = quantity;
            BigDecimal net = lineAmount;
            BigDecimal price = unitPrice;
            if (price == null && grossUnitPrice != null) {
                if (taxRate != null && taxRate.compareTo(BigDecimal.ZERO) > 0) {
                    price = grossUnitPrice.divide(
                            BigDecimal.ONE.add(taxRate.movePointLeft(2)), 4, RoundingMode.HALF_UP);
                    diagnostics.add(ConversionDiagnostic.warning("EDIFACT_GROSS_PRICE_CONVERTED_TO_NET",
                            "lineItems[" + id + "].unitPrice",
                            "PRI+AAB gross unit price " + grossUnitPrice + " converted to net " + price
                                    + " using the line tax rate " + taxRate + "%."));
                } else if (net == null || qty == null) {
                    price = grossUnitPrice;
                    diagnostics.add(ConversionDiagnostic.warning("EDIFACT_GROSS_PRICE_TREATED_AS_NET",
                            "lineItems[" + id + "].unitPrice",
                            "PRI+AAB gross unit price " + grossUnitPrice
                                    + " has no line tax rate to derive the net price; treated as net."));
                }
                // else: net line amount + quantity derive the net price below.
            }
            if (net == null && price != null && qty != null) {
                net = price.multiply(qty).setScale(2, RoundingMode.HALF_UP);
            }
            if (price == null && net != null && qty != null && qty.compareTo(BigDecimal.ZERO) != 0) {
                price = net.divide(qty, 2, RoundingMode.HALF_UP);
            }
            return new LineItem(
                    id, CodecUtils.nonBlankOrDefault(name, "Item " + id), description,
                    qty, unitCode, price, BigDecimal.ONE, net,
                    sellerId, buyerId, standardId, taxCategory, taxRate, allowances, orderLineRef
            );
        }
    }
}
