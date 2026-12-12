package io.einvoice.platform.validation.control;

import io.einvoice.platform.formats.control.SwissQrReferenceUtils;
import io.einvoice.platform.documents.entity.Contact;
import io.einvoice.platform.documents.entity.BusinessDocument;
import io.einvoice.platform.documents.entity.CanonicalInvoice;
import io.einvoice.platform.documents.entity.DocumentType;
import io.einvoice.platform.documents.entity.InvoiceTypeCode;
import io.einvoice.platform.documents.entity.AllowanceCharge;
import io.einvoice.platform.documents.entity.BillingPeriod;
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
import io.einvoice.platform.formats.entity.DocumentValidator;
import jakarta.enterprise.context.ApplicationScoped;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Comprehensive EN 16931-aligned invoice attribute validator verifying:
 * - Header metadata, ISO-4217 currency, date chronology, and billing period
 * - Seller, buyer, and delivery party attributes (names, ISO-3166 country codes, addresses, VAT IDs, contacts)
 * - Line item attributes (unique IDs, names, quantities, unit prices, line math, tax category/rate)
 * - Tax subtotals (rate bounds, category-rate consistency, VAT math)
 * - Allowances & charges (amounts, percentages, tax rates)
 * - Monetary totals cross-checks (lines -> net -> tax -> gross -> payable)
 * - Payment means & terms (IBAN Mod-97, ISO 9362 BIC, QR-IBAN/QRR consistency, QRR Mod-10, SCOR ISO 11649)
 *
 * Severity policy (strict by default, maintainer decision 2026-12-12): arithmetic
 * inconsistencies beyond rounding tolerance, invalid payment identifiers
 * (IBAN/QRR/SCOR checksums, QRR without QR-IBAN), negative payable on a
 * non-credit-note, missing invoice number and empty lines are ERRORs and
 * block conversion unless the caller explicitly opts into best-effort
 * conversion (failOnValidationError=false).
 */
@ApplicationScoped
public class InvoiceValidator implements DocumentValidator {

    private static final BigDecimal ROUNDING_TOLERANCE = new BigDecimal("0.05");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final Set<String> ISO_COUNTRIES = Set.of(Locale.getISOCountries());
    private static final Pattern BIC_PATTERN = Pattern.compile("^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern SWISS_VAT_PATTERN = Pattern.compile("^CHE-?\\d{3}\\.?\\d{3}\\.?\\d{3}(\\s?(MWST|TVA|IVA))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern GENERIC_VAT_PATTERN = Pattern.compile("^[A-Z]{2}[A-Z0-9.\\-\\s]{4,20}$", Pattern.CASE_INSENSITIVE);

    @Override
    public DocumentType supportedDocumentType() {
        return DocumentType.INVOICE;
    }

    @Override
    public List<ConversionDiagnostic> validate(BusinessDocument document) {
        if (!(document instanceof CanonicalInvoice invoice)) {
            return List.of(ConversionDiagnostic.error("INVALID_DOC_TYPE", "$", "Expected CanonicalInvoice"));
        }
        List<ConversionDiagnostic> diagnostics = new ArrayList<>();

        validateHeaderAndDates(invoice, diagnostics);
        validateParty(invoice.seller(), "seller", true, diagnostics);
        validateParty(invoice.buyer(), "buyer", false, diagnostics);
        if (invoice.deliveryParty() != null) {
            validateParty(invoice.deliveryParty(), "deliveryParty", false, diagnostics);
        }
        validateLineItems(invoice, diagnostics);
        validateAllowancesCharges(invoice.allowancesCharges(), "allowancesCharges", diagnostics);
        validateTaxSubtotals(invoice.taxSubtotals(), diagnostics);
        validateTotals(invoice, diagnostics);
        validatePaymentMeans(invoice.paymentMeans(), diagnostics);
        validatePaymentTerms(invoice.paymentTerms(), diagnostics);

        return diagnostics;
    }

    private void validateHeaderAndDates(CanonicalInvoice invoice, List<ConversionDiagnostic> diagnostics) {
        if (isBlank(invoice.documentNumber())) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_INVOICE_NUMBER", "documentNumber",
                    "Invoice number (BT-1) is missing; target formats may substitute a generated placeholder."));
        }
        if (invoice.issueDate() == null) {
            diagnostics.add(ConversionDiagnostic.warning("MISSING_ISSUE_DATE", "issueDate",
                    "Invoice issue date (BT-2) is missing."));
        }
        if (invoice.issueDate() != null && invoice.dueDate() != null
                && invoice.dueDate().isBefore(invoice.issueDate())) {
            diagnostics.add(ConversionDiagnostic.error("DUE_DATE_BEFORE_ISSUE_DATE", "dueDate",
                    "Payment due date (" + invoice.dueDate() + ") cannot precede invoice issue date (" + invoice.issueDate() + ")."));
        }

        BillingPeriod bp = invoice.billingPeriod();
        if (bp != null && bp.startDate() != null && bp.endDate() != null
                && bp.endDate().isBefore(bp.startDate())) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_BILLING_PERIOD", "billingPeriod",
                    "Billing period endDate (" + bp.endDate() + ") cannot precede startDate (" + bp.startDate() + ")."));
        }

        if (!isValidIsoCurrency(invoice.currencyCode())) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_CURRENCY", "currencyCode",
                    "Currency code (BT-5) must be a valid ISO-4217 3-letter code, got: " + invoice.currencyCode()));
        }
    }

    private void validateParty(Party party, String prefix, boolean sellerRequired, List<ConversionDiagnostic> diagnostics) {
        if (party == null || isBlank(party.name())) {
            if (sellerRequired) {
                diagnostics.add(ConversionDiagnostic.error("MISSING_SELLER", prefix + ".name",
                        "Seller party name (BT-27) is required."));
            } else if ("buyer".equals(prefix)) {
                diagnostics.add(ConversionDiagnostic.warning("MISSING_BUYER", prefix + ".name",
                        "Buyer party name (BT-44) is missing."));
            }
            return;
        }

        PostalAddress addr = party.address();
        if (addr != null && !addr.isEmpty()) {
            if (!isBlank(addr.countryCode())) {
                String cc = addr.countryCode().trim().toUpperCase(Locale.ROOT);
                if (!ISO_COUNTRIES.contains(cc)) {
                    diagnostics.add(ConversionDiagnostic.error("INVALID_COUNTRY_CODE", prefix + ".address.countryCode",
                            "Country code '" + addr.countryCode() + "' is not a valid ISO 3166-1 alpha-2 code."));
                }
            }
            if (isBlank(addr.city()) && !isBlank(addr.postalCode())) {
                diagnostics.add(ConversionDiagnostic.warning("INCOMPLETE_ADDRESS", prefix + ".address.city",
                        "Postal code is specified without a city name."));
            }
        }

        List<TaxRegistration> taxRegistrations = party.taxRegistrations();
        if (taxRegistrations == null) {
            diagnostics.add(ConversionDiagnostic.error("NULL_TAX_REGISTRATIONS", prefix + ".taxRegistrations",
                    "Tax registrations list must not be null."));
            taxRegistrations = List.of();
        }
        for (int i = 0; i < taxRegistrations.size(); i++) {
            TaxRegistration tr = taxRegistrations.get(i);
            if (tr == null || isBlank(tr.id())) {
                continue;
            }
            if (tr.scheme() == null || tr.scheme().equalsIgnoreCase("VAT") || tr.scheme().equalsIgnoreCase("VA")) {
                String vat = tr.id().trim();
                if (!SWISS_VAT_PATTERN.matcher(vat).matches() && !GENERIC_VAT_PATTERN.matcher(vat).matches()) {
                    diagnostics.add(ConversionDiagnostic.warning("INVALID_VAT_ID_FORMAT",
                            prefix + ".taxRegistrations[" + i + "].id",
                            "VAT identifier '" + vat + "' does not match standard Swiss UID/MWST or ISO-prefixed VAT format."));
                }
            }
        }

        if (party.contact() != null && !isBlank(party.contact().email())) {
            if (!EMAIL_PATTERN.matcher(party.contact().email().trim()).matches()) {
                diagnostics.add(ConversionDiagnostic.warning("INVALID_EMAIL_FORMAT", prefix + ".contact.email",
                        "Contact email '" + party.contact().email() + "' is not a valid email address."));
            }
        }
    }

    private void validateLineItems(CanonicalInvoice invoice, List<ConversionDiagnostic> diagnostics) {
        boolean isCreditNote = invoice.typeCode() == InvoiceTypeCode.CREDIT_NOTE;
        Set<String> seenIds = new HashSet<>();

        // The canonical model normalizes null lists to empty, but validate defensively:
        // a null list or null element must yield an ERROR diagnostic, never an NPE.
        List<LineItem> lineItems = invoice.lineItems();
        if (lineItems == null) {
            diagnostics.add(ConversionDiagnostic.error("NULL_LINE_ITEMS", "lineItems",
                    "Line items list must not be null."));
            return;
        }
        if (lineItems.isEmpty()) {
            // A payment-slip source (Swiss QR-bill) legitimately carries no line
            // items. With Swico billing info it carries a line-extension total;
            // without it, the net/tax split is unknown and totals carry only a
            // positive payable amount. Either is material content; an invoice
            // with neither lines nor any positive total is materially empty.
            MonetaryTotals totals = invoice.totals();
            boolean hasLineTotal = totals != null && totals.lineExtensionAmount() != null
                    && totals.lineExtensionAmount().compareTo(BigDecimal.ZERO) != 0;
            boolean hasPayable = totals != null && totals.payableAmount() != null
                    && totals.payableAmount().compareTo(BigDecimal.ZERO) > 0;
            if (!hasLineTotal && !hasPayable) {
                diagnostics.add(ConversionDiagnostic.error("EMPTY_INVOICE_LINES", "lineItems",
                        "Invoice must contain at least one line item (BG-25)."));
            }
            return;
        }
        for (int i = 0; i < lineItems.size(); i++) {
            LineItem item = lineItems.get(i);
            String path = "lineItems[" + i + "]";
            if (item == null) {
                diagnostics.add(ConversionDiagnostic.error("NULL_LINE_ITEM", path,
                        "Line item must not be null."));
                continue;
            }

            if (isBlank(item.id())) {
                diagnostics.add(ConversionDiagnostic.warning("MISSING_LINE_ID", path + ".id",
                        "Line item ID (BT-126) is missing."));
            } else if (!seenIds.add(item.id().trim())) {
                diagnostics.add(ConversionDiagnostic.error("DUPLICATE_LINE_ID", path + ".id",
                        "Duplicate line item ID '" + item.id() + "'."));
            }

            if (isBlank(item.name())) {
                diagnostics.add(ConversionDiagnostic.error("MISSING_LINE_NAME", path + ".name",
                        "Line item name (BT-153) is required."));
            }

            if (item.quantity() == null) {
                diagnostics.add(ConversionDiagnostic.error("MISSING_LINE_QUANTITY", path + ".quantity",
                        "Line item quantity (BT-129) is required."));
            } else if (item.quantity().compareTo(BigDecimal.ZERO) < 0) {
                diagnostics.add(ConversionDiagnostic.error("NEGATIVE_LINE_QUANTITY", path + ".quantity",
                        "Line item quantity (BT-129) cannot be negative: " + item.quantity()));
            } else if (!isCreditNote && item.quantity().compareTo(BigDecimal.ZERO) == 0) {
                diagnostics.add(ConversionDiagnostic.warning("ZERO_LINE_QUANTITY", path + ".quantity",
                        "Line item quantity is zero."));
            }

            if (item.unitPrice() != null && item.unitPrice().compareTo(BigDecimal.ZERO) < 0) {
                diagnostics.add(ConversionDiagnostic.error("NEGATIVE_UNIT_PRICE", path + ".unitPrice",
                        "Line item unit price (BT-146) cannot be negative: " + item.unitPrice()));
            }

            if (item.priceBaseQuantity() != null && item.priceBaseQuantity().compareTo(BigDecimal.ZERO) <= 0) {
                diagnostics.add(ConversionDiagnostic.error("INVALID_PRICE_BASE_QUANTITY", path + ".priceBaseQuantity",
                        "Price base quantity (BT-149) must be greater than zero: " + item.priceBaseQuantity()));
            }

            if (item.lineExtensionAmount() == null) {
                diagnostics.add(ConversionDiagnostic.error("MISSING_LINE_AMOUNT", path + ".lineExtensionAmount",
                        "Line net amount (BT-131) is required."));
            } else if (item.quantity() != null && item.unitPrice() != null) {
                BigDecimal baseQty = (item.priceBaseQuantity() != null && item.priceBaseQuantity().compareTo(BigDecimal.ZERO) > 0)
                        ? item.priceBaseQuantity() : BigDecimal.ONE;
                BigDecimal expected = item.quantity()
                        .multiply(item.unitPrice())
                        .divide(baseQty, 2, RoundingMode.HALF_UP);
                List<AllowanceCharge> lineAcs = item.allowancesCharges() == null
                        ? List.of() : item.allowancesCharges();
                for (AllowanceCharge ac : lineAcs) {
                    if (ac != null && ac.amount() != null) {
                        expected = ac.chargeIndicator() ? expected.add(ac.amount()) : expected.subtract(ac.amount());
                    }
                }
                if (expected.subtract(item.lineExtensionAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                    diagnostics.add(ConversionDiagnostic.error("LINE_AMOUNT_MISMATCH", path + ".lineExtensionAmount",
                            "Line net amount (" + item.lineExtensionAmount() + ") differs from quantity * unitPrice (" + expected + ")."));
                }
            }

            if (item.taxRatePercent() != null) {
                if (item.taxRatePercent().compareTo(BigDecimal.ZERO) < 0 || item.taxRatePercent().compareTo(HUNDRED) > 0) {
                    diagnostics.add(ConversionDiagnostic.error("INVALID_LINE_TAX_RATE", path + ".taxRatePercent",
                            "Line tax rate must be between 0 and 100, got: " + item.taxRatePercent()));
                } else if (isZeroTaxCategory(item.taxCategory()) && item.taxRatePercent().compareTo(BigDecimal.ZERO) != 0) {
                    diagnostics.add(ConversionDiagnostic.error("TAX_CATEGORY_RATE_MISMATCH", path + ".taxCategory",
                            "Tax category " + item.taxCategory() + " requires a 0% tax rate, got: " + item.taxRatePercent() + "%."));
                }
            }

            validateAllowancesCharges(item.allowancesCharges(), path + ".allowancesCharges", diagnostics);
        }
    }

    private void validateAllowancesCharges(List<AllowanceCharge> list, String prefix, List<ConversionDiagnostic> diagnostics) {
        if (list == null) {
            diagnostics.add(ConversionDiagnostic.error("NULL_ALLOWANCES_CHARGES", prefix,
                    "Allowances/charges list must not be null."));
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            AllowanceCharge ac = list.get(i);
            String path = prefix + "[" + i + "]";
            if (ac == null) {
                diagnostics.add(ConversionDiagnostic.error("NULL_ALLOWANCE_CHARGE", path,
                        "Allowance/charge must not be null."));
                continue;
            }
            if (ac.amount() == null || ac.amount().compareTo(BigDecimal.ZERO) < 0) {
                diagnostics.add(ConversionDiagnostic.error("INVALID_ALLOWANCE_CHARGE_AMOUNT", path + ".amount",
                        "Allowance/charge amount must be non-negative, got: " + ac.amount()));
            }
            if (ac.multiplierPercent() != null
                    && (ac.multiplierPercent().compareTo(BigDecimal.ZERO) < 0 || ac.multiplierPercent().compareTo(HUNDRED) > 0)) {
                diagnostics.add(ConversionDiagnostic.error("INVALID_ALLOWANCE_CHARGE_PERCENT", path + ".multiplierPercent",
                        "Allowance/charge percentage must be between 0 and 100, got: " + ac.multiplierPercent()));
            }
            if (ac.taxRatePercent() != null
                    && (ac.taxRatePercent().compareTo(BigDecimal.ZERO) < 0 || ac.taxRatePercent().compareTo(HUNDRED) > 0)) {
                diagnostics.add(ConversionDiagnostic.error("INVALID_TAX_RATE", path + ".taxRatePercent",
                        "Allowance/charge tax rate must be between 0 and 100, got: " + ac.taxRatePercent()));
            }
        }
    }

    private void validateTaxSubtotals(List<TaxSubtotal> subtotals, List<ConversionDiagnostic> diagnostics) {
        if (subtotals == null) {
            diagnostics.add(ConversionDiagnostic.error("NULL_TAX_SUBTOTALS", "taxSubtotals",
                    "Tax subtotals list must not be null."));
            return;
        }
        for (int i = 0; i < subtotals.size(); i++) {
            TaxSubtotal ts = subtotals.get(i);
            String path = "taxSubtotals[" + i + "]";
            if (ts == null) {
                diagnostics.add(ConversionDiagnostic.error("NULL_TAX_SUBTOTAL", path,
                        "Tax subtotal must not be null."));
                continue;
            }

            if (ts.ratePercent() != null) {
                if (ts.ratePercent().compareTo(BigDecimal.ZERO) < 0 || ts.ratePercent().compareTo(HUNDRED) > 0) {
                    diagnostics.add(ConversionDiagnostic.error("INVALID_TAX_RATE", path + ".ratePercent",
                            "Tax subtotal rate must be between 0 and 100, got: " + ts.ratePercent()));
                } else if (ts.category() != null && isZeroTaxCategory(ts.category())
                        && ts.ratePercent().compareTo(BigDecimal.ZERO) != 0) {
                    diagnostics.add(ConversionDiagnostic.error("TAX_CATEGORY_RATE_MISMATCH", path + ".category",
                            "Tax category " + ts.category() + " requires a 0% tax rate, got: " + ts.ratePercent() + "%."));
                }
            }

            if (ts.taxableAmount() != null && ts.taxAmount() != null && ts.ratePercent() != null) {
                BigDecimal expectedTax = ts.taxableAmount()
                        .multiply(ts.ratePercent())
                        .divide(HUNDRED, 2, RoundingMode.HALF_UP);
                if (expectedTax.subtract(ts.taxAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                    diagnostics.add(ConversionDiagnostic.error("TAX_CALCULATION_MISMATCH", path + ".taxAmount",
                            "Tax amount (" + ts.taxAmount() + ") differs from taxableAmount * rate (" + expectedTax + ")."));
                }
            }
        }
    }

    private void validateTotals(CanonicalInvoice invoice, List<ConversionDiagnostic> diagnostics) {
        MonetaryTotals totals = invoice.totals();
        if (totals == null || totals.payableAmount() == null) {
            diagnostics.add(ConversionDiagnostic.error("MISSING_PAYABLE_AMOUNT", "totals.payableAmount",
                    "Payable amount (BT-115) is required."));
            return;
        }

        if (invoice.typeCode() != InvoiceTypeCode.CREDIT_NOTE && totals.payableAmount().compareTo(BigDecimal.ZERO) < 0) {
            diagnostics.add(ConversionDiagnostic.error("NEGATIVE_PAYABLE_AMOUNT", "totals.payableAmount",
                    "Payable amount (" + totals.payableAmount() + ") is negative on a non-credit-note invoice."));
        }

        List<LineItem> lineItems = invoice.lineItems() == null ? List.of() : invoice.lineItems();
        if (!lineItems.isEmpty() && totals.lineExtensionAmount() != null) {
            BigDecimal sumLines = lineItems.stream()
                    .filter(item -> item != null)
                    .map(LineItem::lineExtensionAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sumLines.subtract(totals.lineExtensionAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("LINE_TOTAL_MISMATCH", "totals.lineExtensionAmount",
                        "Sum of line net amounts (" + sumLines + ") differs from declared lineExtensionAmount ("
                                + totals.lineExtensionAmount() + ")."));
            }
        }

        if (totals.lineExtensionAmount() != null && totals.taxExclusiveAmount() != null) {
            BigDecimal allowances = totals.allowanceTotalAmount() != null ? totals.allowanceTotalAmount() : BigDecimal.ZERO;
            BigDecimal charges = totals.chargeTotalAmount() != null ? totals.chargeTotalAmount() : BigDecimal.ZERO;
            BigDecimal expectedNet = totals.lineExtensionAmount().subtract(allowances).add(charges);
            if (expectedNet.subtract(totals.taxExclusiveAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("TAX_EXCLUSIVE_MISMATCH", "totals.taxExclusiveAmount",
                        "lineExtensionAmount - allowances + charges (" + expectedNet
                                + ") differs from taxExclusiveAmount (" + totals.taxExclusiveAmount() + ")."));
            }
        }

        if (totals.taxExclusiveAmount() != null && totals.taxTotalAmount() != null && totals.taxInclusiveAmount() != null) {
            BigDecimal expectedGross = totals.taxExclusiveAmount().add(totals.taxTotalAmount());
            if (expectedGross.subtract(totals.taxInclusiveAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("GROSS_TOTAL_MISMATCH", "totals.taxInclusiveAmount",
                        "taxExclusiveAmount (" + totals.taxExclusiveAmount() + ") + taxTotalAmount ("
                                + totals.taxTotalAmount() + ") differs from taxInclusiveAmount ("
                                + totals.taxInclusiveAmount() + ")."));
            }
        }

        List<TaxSubtotal> taxSubtotals = invoice.taxSubtotals() == null ? List.of() : invoice.taxSubtotals();
        if (!taxSubtotals.isEmpty() && totals.taxTotalAmount() != null) {
            BigDecimal sumTax = taxSubtotals.stream()
                    .filter(ts -> ts != null)
                    .map(TaxSubtotal::taxAmount)
                    .filter(v -> v != null)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sumTax.subtract(totals.taxTotalAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("TAX_SUBTOTAL_MISMATCH", "totals.taxTotalAmount",
                        "Sum of tax subtotals (" + sumTax + ") differs from taxTotalAmount ("
                                + totals.taxTotalAmount() + ")."));
            }
        }

        if (totals.taxInclusiveAmount() != null && totals.payableAmount() != null) {
            BigDecimal prepaid = totals.prepaidAmount() != null ? totals.prepaidAmount() : BigDecimal.ZERO;
            BigDecimal rounding = totals.roundingAmount() != null ? totals.roundingAmount() : BigDecimal.ZERO;
            BigDecimal expectedPayable = totals.taxInclusiveAmount().subtract(prepaid).add(rounding);
            if (expectedPayable.subtract(totals.payableAmount()).abs().compareTo(ROUNDING_TOLERANCE) > 0) {
                diagnostics.add(ConversionDiagnostic.error("PAYABLE_AMOUNT_MISMATCH", "totals.payableAmount",
                        "taxInclusiveAmount - prepaid + rounding (" + expectedPayable
                                + ") differs from payableAmount (" + totals.payableAmount() + ")."));
            }
        }
    }

    private void validatePaymentMeans(PaymentMeans pm, List<ConversionDiagnostic> diagnostics) {
        if (pm == null) {
            return;
        }
        String iban = null;
        if (pm.bankAccount() != null) {
            if (!isBlank(pm.bankAccount().iban())) {
                iban = pm.bankAccount().normalizedIban();
                if (!SwissQrReferenceUtils.isValidIban(iban)) {
                    diagnostics.add(ConversionDiagnostic.error("INVALID_IBAN_CHECKSUM", "paymentMeans.bankAccount.iban",
                            "IBAN '" + iban + "' failed ISO 13616 Mod-97 checksum validation."));
                }
            }
            if (!isBlank(pm.bankAccount().bic())) {
                String bic = pm.bankAccount().bic().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
                if (!BIC_PATTERN.matcher(bic).matches()) {
                    diagnostics.add(ConversionDiagnostic.warning("INVALID_BIC_FORMAT", "paymentMeans.bankAccount.bic",
                            "BIC/SWIFT code '" + bic + "' does not match ISO 9362 format (8 or 11 characters)."));
                }
            }
        }
        if (PaymentMeans.REF_TYPE_QRR.equalsIgnoreCase(pm.referenceType()) && !isBlank(pm.paymentReference())) {
            if (!SwissQrReferenceUtils.isValidQrr(pm.paymentReference())) {
                diagnostics.add(ConversionDiagnostic.error("INVALID_QRR_CHECKSUM", "paymentMeans.paymentReference",
                        "Swiss QRR reference '" + pm.paymentReference() + "' failed Modulo-10 recursive check digit validation."));
            }
            if (iban != null && SwissQrReferenceUtils.isValidIban(iban) && !SwissQrReferenceUtils.isQrIban(iban)) {
                diagnostics.add(ConversionDiagnostic.error("QRR_REQUIRES_QR_IBAN", "paymentMeans.bankAccount.iban",
                        "A Swiss QRR reference requires a Swiss QR-IBAN (IID 30000-31999), got standard IBAN: " + iban));
            }
        } else if (PaymentMeans.REF_TYPE_SCOR.equalsIgnoreCase(pm.referenceType()) && !isBlank(pm.paymentReference())) {
            if (!SwissQrReferenceUtils.isValidScor(pm.paymentReference())) {
                diagnostics.add(ConversionDiagnostic.error("INVALID_SCOR_CHECKSUM", "paymentMeans.paymentReference",
                        "ISO 11649 SCOR creditor reference '" + pm.paymentReference() + "' failed checksum validation."));
            }
        }
    }

    private void validatePaymentTerms(PaymentTerms terms, List<ConversionDiagnostic> diagnostics) {
        if (terms == null) {
            return;
        }
        if (terms.netDays() != null && terms.netDays() < 0) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_PAYMENT_TERMS", "paymentTerms.netDays",
                    "Payment netDays cannot be negative: " + terms.netDays()));
        }
        if (terms.discountDays() != null && terms.discountDays() < 0) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_PAYMENT_TERMS", "paymentTerms.discountDays",
                    "Payment discountDays cannot be negative: " + terms.discountDays()));
        }
        if (terms.discountPercent() != null
                && (terms.discountPercent().compareTo(BigDecimal.ZERO) < 0 || terms.discountPercent().compareTo(HUNDRED) > 0)) {
            diagnostics.add(ConversionDiagnostic.error("INVALID_PAYMENT_TERMS", "paymentTerms.discountPercent",
                    "Payment discountPercent must be between 0 and 100, got: " + terms.discountPercent()));
        }
        if (terms.netDays() != null && terms.discountDays() != null && terms.discountDays() > terms.netDays()) {
            diagnostics.add(ConversionDiagnostic.warning("INVALID_PAYMENT_TERMS", "paymentTerms.discountDays",
                    "Discount days (" + terms.discountDays() + ") exceed net payment days (" + terms.netDays() + ")."));
        }
    }

    private static boolean isValidIsoCurrency(String code) {
        if (isBlank(code) || !code.matches("[A-Z]{3}")) {
            return false;
        }
        try {
            Currency.getInstance(code);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean isZeroTaxCategory(TaxCategory category) {
        return category == TaxCategory.ZERO_RATED
                || category == TaxCategory.EXEMPT
                || category == TaxCategory.REVERSE_CHARGE
                || category == TaxCategory.INTRA_COMMUNITY
                || category == TaxCategory.EXPORT
                || category == TaxCategory.OUTSIDE_SCOPE;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
