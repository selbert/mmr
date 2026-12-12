package io.einvoice.platform.formats.control;

import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.BankAccount;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SIX Swiss QR-bill (SPC 0200) payload codec with Swico S1 structured billing information support.
 * Preserves invoice metadata (invoice number, date, customer ref, VAT ID, VAT rate, payment terms)
 * inside line 31 (//S1/...) when converting between rich e-invoice formats and Swiss QR-bill.
 */
@ApplicationScoped
public class SwissQrBillCodec implements FormatCodec {

    private static final DateTimeFormatter SWICO_DATE = DateTimeFormatter.ofPattern("yyMMdd");

    private static final FormatDescriptor DESCRIPTOR = new FormatDescriptor(
            FormatId.SWISS_QR_BILL,
            "Swiss QR-bill (SIX SPC 0200)",
            "0200 / v2.3",
            "Swiss Payment Standards QR-bill payload (SPC 0200) with structured/combined addresses, QRR/SCOR/NON references, and Swico S1 billing tags.",
            "text/plain; charset=UTF-8",
            List.of("text/plain", "application/octet-stream"),
            "txt",
            Set.of(DocumentType.INVOICE),
            EnumSet.of(
                    FormatCapability.BANK_ACCOUNT,
                    FormatCapability.QR_REFERENCE,
                    FormatCapability.BUYER_REFERENCE,
                    FormatCapability.PAYMENT_TERMS,
                    FormatCapability.NOTES
            )
    );

    @Override
    public FormatDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public DetectionResult detect(byte[] rawContent, String fileNameHint) {
        if (rawContent == null || rawContent.length < 15) {
            return DetectionResult.noMatch(FormatId.SWISS_QR_BILL);
        }
        String text = new String(rawContent, StandardCharsets.UTF_8);
        String[] lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
        if (lines.length >= 30
                && "SPC".equals(lines[0].trim())
                && "0200".equals(lines[1].trim())
                && "1".equals(lines[2].trim())) {
            boolean hasEpd = lines.length > 30 && "EPD".equals(lines[30].trim());
            double conf = hasEpd ? 0.99 : 0.92;
            return new DetectionResult(FormatId.SWISS_QR_BILL, DocumentType.INVOICE, conf, lines[1].trim(),
                    "Matched Swiss QR-bill SPC 0200 header" + (hasEpd ? " and EPD trailer" : ""));
        }
        return DetectionResult.noMatch(FormatId.SWISS_QR_BILL);
    }

    @Override
    public ParseResult<CanonicalInvoice> parse(byte[] rawContent, DocumentType documentType) {
        String text = new String(rawContent, StandardCharsets.UTF_8);
        String[] lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);
        if (lines.length < 31 || !"SPC".equals(lines[0].trim())) {
            throw new IllegalArgumentException("Invalid Swiss QR-bill payload: expected at least 31 lines starting with SPC");
        }

        List<ConversionDiagnostic> diagnostics = new ArrayList<>();
        CanonicalInvoice.Builder builder = CanonicalInvoice.builder();
        builder.typeCode(InvoiceTypeCode.COMMERCIAL_INVOICE);

        String iban = line(lines, 3);
        Party creditor = parseQrParty(lines, 4);
        BigDecimal amount = CodecUtils.parseDecimal(line(lines, 18));
        CodecUtils.warnDefaultedIdentity(diagnostics, line(lines, 19), "currencyCode", "\"CHF\"");
        String currency = CodecUtils.nonBlankOrDefault(line(lines, 19), "CHF");
        Party debtor = parseQrParty(lines, 20);
        String refType = CodecUtils.nonBlankOrDefault(line(lines, 27), PaymentMeans.REF_TYPE_NON);
        String reference = line(lines, 28);
        String unstructuredMsg = line(lines, 29);
        String billingInfo = lines.length > 31 ? line(lines, 31) : null;

        builder.currencyCode(currency);
        builder.buyer(debtor);
        builder.paymentMeans(new PaymentMeans(
                PaymentMeans.CODE_CREDIT_TRANSFER,
                reference,
                refType,
                iban != null ? new BankAccount(iban, null, creditor != null ? creditor.name() : null, null) : null,
                unstructuredMsg
        ));

        if (unstructuredMsg != null) {
            builder.addNote(unstructuredMsg);
        }

        // Parse optional Swico S1 billing metadata to enrich the canonical invoice!
        Map<String, String> swico = SwissQrReferenceUtils.parseSwicoS1(billingInfo);
        String docNum = swico.get("10");
        if (docNum == null && reference != null) {
            docNum = reference;
        }
        builder.documentNumber(docNum);

        LocalDate issueDate = CodecUtils.parseFlexibleDate(swico.get("11"));
        builder.issueDate(issueDate);
        builder.buyerReference(swico.get("20"));

        String vatNo = swico.get("30");
        if (vatNo != null && creditor != null) {
            String formattedVat = vatNo.matches("\\d{9}")
                    ? "CHE-" + vatNo.substring(0, 3) + "." + vatNo.substring(3, 6) + "." + vatNo.substring(6, 9) + " MWST"
                    : vatNo;
            List<TaxRegistration> taxes = new ArrayList<>(creditor.taxRegistrations());
            taxes.add(TaxRegistration.vat(formattedVat));
            creditor = new Party(creditor.name(), creditor.tradingName(), creditor.partyId(),
                    creditor.electronicAddress(), taxes, creditor.address(), creditor.contact());
        }
        builder.seller(creditor);

        BigDecimal taxRate = CodecUtils.parseDecimal(swico.get("32"));
        if (amount != null && taxRate != null && taxRate.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal divisor = BigDecimal.ONE.add(taxRate.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP));
            BigDecimal net = amount.divide(divisor, 2, RoundingMode.HALF_UP);
            BigDecimal tax = amount.subtract(net);
            builder.addTaxSubtotal(new TaxSubtotal(net, tax, TaxCategory.STANDARD, taxRate, null));
            builder.totals(new MonetaryTotals(net, null, null, net, tax, amount, null, null, amount));
        } else if (amount != null && taxRate != null && taxRate.compareTo(BigDecimal.ZERO) == 0) {
            builder.addTaxSubtotal(new TaxSubtotal(amount, BigDecimal.ZERO, TaxCategory.ZERO_RATED, taxRate, null));
            builder.totals(new MonetaryTotals(amount, null, null, amount, BigDecimal.ZERO, amount, null, null, amount));
        } else if (amount != null) {
            // No VAT rate in the QR-bill: net/tax split is unknown. Preserve it
            // as null instead of inventing a 0.00 tax total.
            builder.totals(new MonetaryTotals(null, null, null, null, null, amount, null, null, amount));
            CodecUtils.warnMissingNumericValue(diagnostics, null, "totals.taxTotalAmount");
        } else {
            // Open-amount QR-bill: payable amount is genuinely absent, not zero.
            CodecUtils.warnMissingNumericValue(diagnostics, null, "totals.payableAmount");
        }

        String termsCode = swico.get("40");
        if (termsCode != null) {
            // Format e.g. "0:30" (0% discount, 30 days net) or "2:10;0:30"
            Integer netDays = parseSwicoNetDays(termsCode);
            LocalDate due = (issueDate != null && netDays != null) ? issueDate.plusDays(netDays) : null;
            builder.dueDate(due);
            // A non-zero "<percent>:<days>" segment is a cash discount, e.g.
            // the "2:10" in "2:10;0:30"; carry it instead of dropping it.
            BigDecimal discountPercent = null;
            Integer discountDays = null;
            for (String part : termsCode.split(";")) {
                String[] kv = part.split(":");
                if (kv.length == 2) {
                    BigDecimal pct = CodecUtils.parseDecimal(kv[0].trim());
                    if (pct != null && pct.compareTo(BigDecimal.ZERO) > 0) {
                        try {
                            discountPercent = pct;
                            discountDays = Integer.parseInt(kv[1].trim());
                        } catch (NumberFormatException ignored) {
                            discountPercent = null;
                        }
                    }
                }
            }
            builder.paymentTerms(new PaymentTerms("Swico S1 terms: " + termsCode, due, netDays,
                    discountPercent, discountDays));
        }

        if (swico.isEmpty()) {
            diagnostics.add(ConversionDiagnostic.info("SWISS_QR_NO_SWICO_S1", "billingInfo",
                    "Swiss QR-bill contains no Swico S1 structured billing info; invoice number/date/VAT breakdown were inferred or left minimal."));
        }

        return new ParseResult<>(builder.build(), line(lines, 1), diagnostics);
    }

    @Override
    public SerializeResult serialize(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            throw new IllegalArgumentException("Swiss QR-bill codec supports INVOICE documents only");
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();

        String currency = CodecUtils.nonBlankOrDefault(invoice.currencyCode(), "CHF").toUpperCase();
        if (invoice.currencyCode() == null || invoice.currencyCode().isBlank()) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED", "currencyCode",
                    "currencyCode is missing; the Swiss QR-bill requires a currency, so it will be "
                            + "defaulted to CHF instead of being carried over from the source."));
        } else if (!"CHF".equals(currency) && !"EUR".equals(currency)) {
            // SPC 0200 permits CHF and EUR only; emitting any other currency
            // would produce a QR-bill no Swiss payment system accepts.
            throw new ConversionException(422, "SWISS_QR_UNSUPPORTED_CURRENCY",
                    "Swiss QR-bill only permits CHF or EUR; found '" + currency + "'. "
                            + "Convert the invoice currency before generating a QR-bill.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_UNSUPPORTED_CURRENCY", "currencyCode",
                            "Currency '" + currency + "' cannot be carried by a Swiss QR-bill (CHF/EUR only).")));
        }

        // Fail closed on payments: a Swiss QR-bill is a payment instruction.
        // Inventing an IBAN or a payment reference, or silently dropping the
        // sign/type of a credit note, would send money to the wrong account
        // or make the payment unreconcilable. Reject instead of guessing.
        if (invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE) {
            throw new ConversionException(422, "SWISS_QR_CREDIT_NOTE_UNSUPPORTED",
                    "Swiss QR-bill cannot represent a credit note (type 381); "
                            + "a QR-bill is a payment request and has no way to carry a negative amount or credit-note type.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_CREDIT_NOTE_UNSUPPORTED", "typeCode",
                            "Credit notes cannot be converted to Swiss QR-bill.")));
        }

        // Credit notes are rejected above; any other non-commercial type (debit,
        // corrected, prepayment, self-billed) becomes a plain payment request.
        CodecUtils.warnIfTypeCodeCollapsed(invoice, diagnostics, "Swiss QR-bill");

        BigDecimal payable = CodecUtils.effectivePayableAmount(invoice);
        if (payable != null && payable.compareTo(BigDecimal.ZERO) < 0) {
            throw new ConversionException(422, "SWISS_QR_NEGATIVE_AMOUNT",
                    "Swiss QR-bill cannot represent a negative payable amount (" + payable + "); "
                            + "use a credit note in a rich format instead.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_NEGATIVE_AMOUNT", "totals.payableAmount",
                            "Negative payable amount cannot be converted to Swiss QR-bill.")));
        }

        String iban = invoice.paymentMeans() != null && invoice.paymentMeans().bankAccount() != null
                ? invoice.paymentMeans().bankAccount().normalizedIban() : null;
        if (iban == null || iban.isBlank()) {
            throw new ConversionException(422, "SWISS_QR_MISSING_IBAN",
                    "Swiss QR-bill requires an IBAN; the source invoice has none. "
                            + "Add the creditor IBAN to the source invoice instead of using a placeholder.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_MISSING_IBAN", "paymentMeans.bankAccount.iban",
                            "Source invoice had no IBAN; refusing to emit a QR-bill with a placeholder IBAN.")));
        }
        if (!SwissQrReferenceUtils.isValidIban(iban)) {
            throw new ConversionException(422, "SWISS_QR_INVALID_IBAN",
                    "Swiss QR-bill requires a valid IBAN (ISO 13616 Mod-97); got '" + iban + "'.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_INVALID_IBAN", "paymentMeans.bankAccount.iban",
                            "IBAN failed the Mod-97 check.")));
        }

        if (!(iban.startsWith("CH") || iban.startsWith("LI"))) {
            throw new ConversionException(422, "SWISS_QR_UNSUPPORTED_IBAN_COUNTRY",
                    "Swiss QR-bill requires a Swiss or Liechtenstein IBAN (CH/LI); got '" + iban + "'.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_UNSUPPORTED_IBAN_COUNTRY",
                            "paymentMeans.bankAccount.iban",
                            "Only CH/LI IBANs can be used on a Swiss QR-bill.")));
        }
        if (iban.length() != 21) {
            throw new ConversionException(422, "SWISS_QR_INVALID_IBAN",
                    "Swiss QR-bill requires a 21-character CH/LI IBAN; got '" + iban + "'.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_INVALID_IBAN", "paymentMeans.bankAccount.iban",
                            "CH/LI IBAN must be 21 characters long.")));
        }

        if (invoice.seller() == null || invoice.seller().name() == null || invoice.seller().name().isBlank()) {
            throw new ConversionException(422, "SWISS_QR_MISSING_CREDITOR",
                    "Swiss QR-bill requires a creditor name; the source invoice has no seller name. "
                            + "Refusing to invent a creditor for a payment instruction.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_MISSING_CREDITOR", "seller.name",
                            "Source invoice had no creditor (seller) name.")));
        }

        boolean qrIban = SwissQrReferenceUtils.isQrIban(iban);
        String rawRef = invoice.paymentMeans() != null ? invoice.paymentMeans().paymentReference() : null;
        String refType;
        String reference;

        if (qrIban) {
            refType = PaymentMeans.REF_TYPE_QRR;
            if (SwissQrReferenceUtils.isValidQrr(rawRef)) {
                reference = rawRef.replaceAll("\\s+", "");
            } else {
                throw new ConversionException(422, "SWISS_QR_INVALID_QRR",
                        "A QR-IBAN requires a valid 27-digit QRR reference (Mod-10); got '"
                                + rawRef + "'. Fix the payment reference in the source invoice; "
                                + "a QRR must not be invented from the document number.",
                        List.of(ConversionDiagnostic.error("SWISS_QR_INVALID_QRR", "paymentMeans.paymentReference",
                                "QR-IBAN requires a valid QRR reference.")));
            }
        } else {
            if (SwissQrReferenceUtils.isValidScor(rawRef)) {
                refType = PaymentMeans.REF_TYPE_SCOR;
                reference = rawRef.replaceAll("\\s+", "").toUpperCase();
            } else if (rawRef == null || rawRef.isBlank()) {
                refType = PaymentMeans.REF_TYPE_NON;
                reference = "";
            } else {
                throw new ConversionException(422, "SWISS_QR_INVALID_REFERENCE",
                        "Payment reference '" + rawRef + "' is not a valid ISO 11649 SCOR reference; "
                                + "with a non-QR IBAN, provide a valid SCOR reference or leave the reference blank (NON). "
                                + "A SCOR reference must not be invented from an arbitrary string.",
                        List.of(ConversionDiagnostic.error("SWISS_QR_INVALID_REFERENCE", "paymentMeans.paymentReference",
                                "Payment reference is not a valid SCOR reference.")));
            }
        }

        CodecUtils.warnIfLineAllowancesUnsupported(invoice, diagnostics, "Swiss QR-bill");
        boolean payableKnown = (invoice.totals() != null
                && (invoice.totals().payableAmount() != null || invoice.totals().taxInclusiveAmount() != null
                || invoice.totals().taxExclusiveAmount() != null || invoice.totals().lineExtensionAmount() != null))
                || invoice.lineItems().stream().anyMatch(item -> item.lineExtensionAmount() != null);
        if (!payableKnown) {
            CodecUtils.warnDefaultedNumericValue(diagnostics, null, "totals.payableAmount",
                    "written as an open amount (empty) because no payable amount is known");
        } else if (payable != null && payable.setScale(2, RoundingMode.HALF_UP).compareTo(BigDecimal.ZERO) == 0) {
            // A known zero payable must not silently become an open-amount
            // bill the payer could fill in with any amount.
            throw new ConversionException(422, "SWISS_QR_ZERO_AMOUNT",
                    "Swiss QR-bill cannot represent a zero payable amount; "
                            + "an empty amount would turn it into an open-amount bill. "
                            + "There is nothing to pay on this invoice.",
                    List.of(ConversionDiagnostic.error("SWISS_QR_ZERO_AMOUNT", "totals.payableAmount",
                            "Zero payable amount cannot be converted to Swiss QR-bill.")));
        }
        String amountStr = payable != null && payable.compareTo(BigDecimal.ZERO) > 0
                ? CodecUtils.formatAmount(payable) : "";

        // Build Swico S1 structured billing metadata to maximize fidelity!
        Map<String, String> swico = new LinkedHashMap<>();
        if (invoice.documentNumber() != null) {
            swico.put("10", invoice.documentNumber());
        }
        if (invoice.issueDate() != null) {
            swico.put("11", invoice.issueDate().format(SWICO_DATE));
        }
        if (invoice.buyerReference() != null) {
            swico.put("20", invoice.buyerReference());
        }
        if (invoice.seller() != null) {
            invoice.seller().vatId().ifPresent(vat -> {
                // Swico field 30 is the Swiss VAT number (9 digits). Only a
                // Swiss VAT id (CHE-xxx.xxx.xxx MWST, or a bare 9-digit
                // number) may be written there: stripping the country prefix
                // from e.g. DE123456789 would re-parse as an invented Swiss
                // VAT id (CHE-123.456.789 MWST), so omit + warn instead.
                String trimmed = vat.trim();
                String digits = trimmed.replaceAll("\\D", "");
                boolean swissVat = trimmed.regionMatches(true, 0, "CHE", 0, 3)
                        || trimmed.matches("\\d{9}");
                if (swissVat && digits.length() == 9) {
                    swico.put("30", digits);
                } else {
                    diagnostics.add(ConversionDiagnostic.warning("LOSS_SELLER_VAT_ID", "seller.taxRegistrations",
                            "Seller VAT id '" + vat + "' is not a Swiss VAT number and cannot be carried "
                                    + "in Swico S1 field 30; it was omitted rather than rewritten as a Swiss VAT id."));
                }
            });
        }
        // Swico field 32 only from a genuinely known rate: an explicit tax
        // subtotal, or a single rate shared by all lines. Never invent 0.
        BigDecimal knownRate = null;
        if (invoice.taxSubtotals().size() == 1 && invoice.taxSubtotals().getFirst().ratePercent() != null) {
            knownRate = invoice.taxSubtotals().getFirst().ratePercent();
        } else if (!invoice.lineItems().isEmpty()
                && invoice.lineItems().stream().allMatch(item -> item.taxRatePercent() != null)
                && invoice.lineItems().stream().map(item -> item.taxRatePercent().stripTrailingZeros())
                        .distinct().count() == 1) {
            knownRate = invoice.lineItems().getFirst().taxRatePercent();
        }
        if (knownRate != null) {
            swico.put("32", knownRate.stripTrailingZeros().toPlainString());
        } else if (invoice.taxSubtotals().size() <= 1) {
            CodecUtils.warnDefaultedNumericValue(diagnostics, null, "taxSubtotals[0].ratePercent",
                    "omitted from Swico S1 field 32 rather than written as an invented 0 tax rate");
        }
        // Swico field 40 carries payment terms as "[<discount%>:<discountDays>;]0:<netDays>".
        // Derive net days from paymentTerms when the header due date is absent
        // (and vice versa), and warn about anything that cannot be carried
        // instead of dropping it silently.
        PaymentTerms terms = invoice.paymentTerms();
        LocalDate termsDueDate = invoice.dueDate() != null ? invoice.dueDate()
                : (terms != null ? terms.dueDate() : null);
        Integer netDays = terms != null ? terms.netDays() : null;
        if (netDays == null) {
            netDays = CodecUtils.netDaysBetween(invoice.issueDate(), termsDueDate);
        }
        if (netDays != null && netDays >= 0 && netDays <= 999) {
            StringBuilder termsCode = new StringBuilder();
            if (terms != null && terms.discountPercent() != null && terms.discountDays() != null) {
                termsCode.append(terms.discountPercent().stripTrailingZeros().toPlainString())
                        .append(':').append(terms.discountDays()).append(';');
            } else if (terms != null && (terms.discountPercent() != null || terms.discountDays() != null)) {
                // Swico needs percent and days together; half a discount
                // cannot be represented.
                if (terms.discountPercent() != null) {
                    diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DISCOUNT",
                            "paymentTerms.discountPercent",
                            "Swiss QR-bill Swico S1 field 40 carries a cash discount only as "
                                    + "percent and days together; " + terms.discountPercent()
                                    + "% discount without discount days will be omitted."));
                }
                if (terms.discountDays() != null) {
                    diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DISCOUNT",
                            "paymentTerms.discountDays",
                            "Swiss QR-bill Swico S1 field 40 carries a cash discount only as "
                                    + "percent and days together; " + terms.discountDays()
                                    + " discount day(s) without a discount percent will be omitted."));
                }
            }
            swico.put("40", termsCode.append("0:").append(netDays).toString());
        } else {
            if (termsDueDate != null) {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DUE_DATE",
                        "paymentTerms.dueDate",
                        "Swiss QR-bill Swico S1 field 40 carries net days, not a due date; due date "
                                + termsDueDate + " could not be converted to net days "
                                + "(missing issue date or out of range) and will be omitted."));
            }
            if (terms != null && terms.netDays() != null) {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_NET_DAYS",
                        "paymentTerms.netDays",
                        "Swiss QR-bill Swico S1 field 40 cannot carry " + terms.netDays()
                                + " net day(s) (outside 0-999); they will be omitted."));
            }
            CodecUtils.warnIfPaymentTermsDiscountUnsupported(invoice, diagnostics, "Swiss QR-bill");
        }
        if (terms != null && terms.description() != null && !terms.description().isBlank()
                && !terms.description().startsWith("Swico S1 terms:")) {
            diagnostics.add(ConversionDiagnostic.warning("LOSS_PAYMENT_TERMS_DESCRIPTION",
                    "paymentTerms.description",
                    "Swiss QR-bill Swico S1 field 40 carries structured terms only; the payment-terms "
                            + "description will be omitted."));
        }
        List<String> droppedSwicoSegments = new ArrayList<>();
        String billingInfo = SwissQrReferenceUtils.buildSwicoS1(swico, droppedSwicoSegments);
        for (String droppedKey : droppedSwicoSegments) {
            diagnostics.add(ConversionDiagnostic.warning("LOSS_SWICO_SEGMENT", "billingInfo." + droppedKey,
                    "Swico S1 segment /" + droppedKey + "/ did not fit the 140-character billing-info "
                            + "limit and was omitted from the Swiss QR-bill."));
        }

        String unstructuredMsg = "";
        if (invoice.paymentMeans() != null && invoice.paymentMeans().remittanceInformation() != null) {
            unstructuredMsg = truncate(invoice.paymentMeans().remittanceInformation(), 140,
                    diagnostics, "paymentMeans.remittanceInformation");
        } else if (!invoice.notes().isEmpty()) {
            unstructuredMsg = truncate(invoice.notes().getFirst(), 140, diagnostics, "notes[0]");
        } else if (invoice.documentNumber() != null) {
            unstructuredMsg = truncate("Invoice " + invoice.documentNumber(), 140,
                    diagnostics, "documentNumber");
        }

        List<String> out = new ArrayList<>(32);
        out.add("SPC");
        out.add("0200");
        out.add("1");
        out.add(iban);
        appendQrParty(out, invoice.seller(), true, diagnostics, "seller");
        // Ultimate creditor (7 empty lines per spec)
        for (int i = 0; i < 7; i++) {
            out.add("");
        }
        out.add(amountStr);
        out.add(currency);
        appendQrParty(out, invoice.buyer(), false, diagnostics, "buyer");
        out.add(refType);
        out.add(reference);
        out.add(unstructuredMsg);
        out.add("EPD");
        if (!billingInfo.isEmpty()) {
            out.add(billingInfo);
        }

        String payload = String.join("\r\n", out) + "\r\n";
        return new SerializeResult(payload.getBytes(StandardCharsets.UTF_8), "text/plain; charset=UTF-8", "txt", diagnostics);
    }

    private Party parseQrParty(String[] lines, int offset) {
        String addrType = line(lines, offset);
        String name = line(lines, offset + 1);
        if (addrType == null && name == null) {
            return null;
        }
        String line1 = line(lines, offset + 2);
        String line2 = line(lines, offset + 3);
        String zip = line(lines, offset + 4);
        String city = line(lines, offset + 5);
        String country = line(lines, offset + 6);

        PostalAddress addr;
        if ("K".equalsIgnoreCase(addrType)) {
            // Combined address: line1 = street, line2 = "ZIP City"
            String parsedZip = zip;
            String parsedCity = city;
            if (line2 != null && parsedZip == null && parsedCity == null) {
                int sp = line2.indexOf(' ');
                if (sp > 0) {
                    parsedZip = line2.substring(0, sp).trim();
                    parsedCity = line2.substring(sp + 1).trim();
                } else {
                    parsedCity = line2;
                }
            }
            addr = new PostalAddress(line1, null, null, parsedZip, parsedCity, null, country);
        } else {
            addr = new PostalAddress(line1, line2, null, zip, city, null, country);
        }
        return new Party(name, null, null, null, List.of(), addr.isEmpty() ? null : addr, null);
    }

    private void appendQrParty(List<String> out, Party party, boolean required,
                               List<ConversionDiagnostic> diagnostics, String fieldPrefix) {
        if (party == null || party.name() == null || party.name().isBlank()) {
            // Creditor presence is enforced before serialization; an unnamed
            // debtor is omitted rather than invented ("Unknown").
            if (!required && party != null) {
                diagnostics.add(ConversionDiagnostic.warning("LOSS_BUYER_PARTY", fieldPrefix + ".name",
                        "Buyer has no name and cannot be written as QR-bill debtor; the debtor block was omitted."));
            }
            for (int i = 0; i < 7; i++) {
                out.add("");
            }
            return;
        }
        PostalAddress a = party.address();
        String street = a != null ? CodecUtils.nonBlankOrDefault(a.streetName(), "") : "";
        String bldg = a != null ? CodecUtils.nonBlankOrDefault(a.buildingNumber(), "") : "";
        // Split trailing building number if streetName contains both (e.g. "Bahnhofstrasse 10")
        if (bldg.isEmpty() && street.matches(".+\\s+\\d+[A-Za-z]?$")) {
            int lastSpace = street.lastIndexOf(' ');
            bldg = street.substring(lastSpace + 1).trim();
            street = street.substring(0, lastSpace).trim();
        }
        out.add("S");
        out.add(truncate(party.name(), 70, diagnostics, fieldPrefix + ".name"));
        out.add(truncate(street, 70, diagnostics, fieldPrefix + ".address.streetName"));
        out.add(truncate(bldg, 16, diagnostics, fieldPrefix + ".address.buildingNumber"));
        out.add(truncate(a != null ? CodecUtils.nonBlankOrDefault(a.postalCode(), "") : "", 16,
                diagnostics, fieldPrefix + ".address.postalCode"));
        out.add(truncate(a != null ? CodecUtils.nonBlankOrDefault(a.city(), "") : "", 35,
                diagnostics, fieldPrefix + ".address.city"));
        if (a != null && a.countryCode() != null && !a.countryCode().isBlank()) {
            out.add(a.countryCode().toUpperCase());
        } else {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_VALUE_DEFAULTED",
                    fieldPrefix + ".address.countryCode",
                    fieldPrefix + ".address.countryCode is missing; the Swiss QR-bill requires a country, "
                            + "so it will be defaulted to CH instead of being carried over from the source."));
            out.add("CH");
        }
    }

    private static String line(String[] lines, int index) {
        if (index >= lines.length) {
            return null;
        }
        String val = lines[index].trim();
        return val.isEmpty() ? null : val;
    }

    private static String truncate(String s, int max, List<ConversionDiagnostic> diagnostics, String fieldPath) {
        if (s == null) {
            return "";
        }
        String clean = s.replace("\r", " ").replace("\n", " ").trim();
        if (clean.length() <= max) {
            return clean;
        }
        diagnostics.add(ConversionDiagnostic.warning("LOSS_FIELD_TRUNCATED", fieldPath,
                fieldPath + " exceeds the Swiss QR-bill limit of " + max + " characters and was truncated."));
        return clean.substring(0, max);
    }

    private static Integer parseSwicoNetDays(String termsCode) {
        // e.g. "2:10;0:30" -> look for "0:<days>" or last ":<days>"
        String[] parts = termsCode.split(";");
        for (String part : parts) {
            String[] kv = part.split(":");
            if (kv.length == 2 && "0".equals(kv[0].trim())) {
                try {
                    return Integer.parseInt(kv[1].trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return null;
    }
}
