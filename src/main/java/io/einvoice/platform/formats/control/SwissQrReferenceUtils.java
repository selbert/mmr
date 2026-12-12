package io.einvoice.platform.formats.control;

import io.einvoice.platform.documents.entity.PaymentMeans;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Swiss Payment Standards (SIX) utilities:
 * - QR-IBAN detection (CH/LI IBAN with IID in 30000..31999)
 * - Modulo-10 recursive check digit validation & calculation for 27-digit QRR references
 * - ISO 11649 Creditor Reference (SCOR / RF...) check digit validation
 * - Swico S1 structured billing information encoding & decoding (//S1/10/.../11/.../20/.../30/.../32/.../40/...)
 */
public final class SwissQrReferenceUtils {

    private static final int[] MOD10_TABLE = {0, 9, 4, 6, 8, 2, 7, 1, 3, 5};

    private SwissQrReferenceUtils() {
    }

    /**
     * Checks whether an IBAN is a Swiss/Liechtenstein QR-IBAN (IID 30000-31999).
     */
    public static boolean isQrIban(String iban) {
        if (iban == null) {
            return false;
        }
        String norm = iban.replaceAll("\\s+", "").toUpperCase();
        if (norm.length() != 21 || !(norm.startsWith("CH") || norm.startsWith("LI"))) {
            return false;
        }
        try {
            int iid = Integer.parseInt(norm.substring(4, 9));
            return iid >= 30000 && iid <= 31999;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Basic ISO 13616 IBAN Mod-97 check.
     */
    public static boolean isValidIban(String iban) {
        if (iban == null) {
            return false;
        }
        String norm = iban.replaceAll("\\s+", "").toUpperCase();
        if (norm.length() < 15 || norm.length() > 34 || !norm.matches("[A-Z]{2}[0-9]{2}[A-Z0-9]+")) {
            return false;
        }
        String rearranged = norm.substring(4) + norm.substring(0, 4);
        StringBuilder numeric = new StringBuilder(rearranged.length() * 2);
        for (int i = 0; i < rearranged.length(); i++) {
            char c = rearranged.charAt(i);
            if (Character.isDigit(c)) {
                numeric.append(c);
            } else {
                numeric.append(c - 'A' + 10);
            }
        }
        return new BigInteger(numeric.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
    }

    /**
     * Computes the Swiss Modulo-10 recursive check digit for a numeric string.
     */
    public static int computeMod10RecursiveCheckDigit(String digits) {
        int carry = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(i) - '0';
            carry = MOD10_TABLE[(carry + d) % 10];
        }
        return (10 - carry) % 10;
    }

    /**
     * Validates a 27-digit Swiss QRR (QR Reference) using Modulo-10 recursive check digit.
     */
    public static boolean isValidQrr(String reference) {
        if (reference == null) {
            return false;
        }
        String norm = reference.replaceAll("\\s+", "");
        if (!norm.matches("\\d{27}")) {
            return false;
        }
        int expected = computeMod10RecursiveCheckDigit(norm.substring(0, 26));
        int actual = norm.charAt(26) - '0';
        return expected == actual;
    }

    /**
     * Generates a valid 27-digit QRR from up to 26 numeric characters by left-padding with zeros and appending check digit.
     */
    public static String generateValidQrr(String numericSeed) {
        String digits = numericSeed == null ? "" : numericSeed.replaceAll("\\D", "");
        if (digits.length() > 26) {
            digits = digits.substring(digits.length() - 26);
        }
        String padded = "0".repeat(26 - digits.length()) + digits;
        return padded + computeMod10RecursiveCheckDigit(padded);
    }

    /**
     * Validates an ISO 11649 Creditor Reference (SCOR, e.g. RF18539007547034).
     */
    public static boolean isValidScor(String reference) {
        if (reference == null) {
            return false;
        }
        String norm = reference.replaceAll("\\s+", "").toUpperCase();
        if (norm.length() < 5 || norm.length() > 25 || !norm.startsWith("RF") || !norm.matches("RF\\d{2}[A-Z0-9]+")) {
            return false;
        }
        String rearranged = norm.substring(4) + norm.substring(0, 4);
        StringBuilder numeric = new StringBuilder();
        for (int i = 0; i < rearranged.length(); i++) {
            char c = rearranged.charAt(i);
            if (Character.isDigit(c)) {
                numeric.append(c);
            } else {
                numeric.append(c - 'A' + 10);
            }
        }
        return new BigInteger(numeric.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
    }

    /**
     * Infers the structured reference type of a payment reference from its
     * content, for formats that carry the reference but no explicit type
     * (SAP IDoc, UN/EDIFACT, Yellowbill without ReferenceType). Only
     * checksum-valid references are classified: a 27-digit reference with a
     * valid Mod-10 check digit is QRR, an ISO 11649 reference with valid
     * check digits is SCOR, everything else (including blank) is NON.
     * An RF-prefixed string with bad check digits is deliberately not
     * promoted to SCOR.
     */
    public static String inferReferenceType(String reference) {
        if (isValidQrr(reference)) {
            return PaymentMeans.REF_TYPE_QRR;
        }
        if (isValidScor(reference)) {
            return PaymentMeans.REF_TYPE_SCOR;
        }
        return PaymentMeans.REF_TYPE_NON;
    }

    /**
     * Generates a valid ISO 11649 SCOR reference from an invoice/reference string.
     */
    public static String generateValidScor(String rawReference) {
        String clean = rawReference == null ? "0" : rawReference.replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        if (clean.isEmpty()) {
            clean = "0";
        }
        if (clean.length() > 21) {
            clean = clean.substring(0, 21);
        }
        String rearranged = clean + "RF00";
        StringBuilder numeric = new StringBuilder();
        for (int i = 0; i < rearranged.length(); i++) {
            char c = rearranged.charAt(i);
            if (Character.isDigit(c)) {
                numeric.append(c);
            } else {
                numeric.append(c - 'A' + 10);
            }
        }
        int check = 98 - new BigInteger(numeric.toString()).mod(BigInteger.valueOf(97)).intValue();
        return String.format("RF%02d%s", check, clean);
    }

    /**
     * Parses Swico S1 structured billing information (e.g. //S1/10/INV-001/11/261129/30/123456789/32/8.1/40/0:30).
     */
    public static Map<String, String> parseSwicoS1(String billingInfo) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (billingInfo == null || !billingInfo.startsWith("//S1/")) {
            return tags;
        }
        String body = billingInfo.substring(5);
        // Handle escaped slashes \/ by splitting carefully
        java.util.List<String> tokens = new java.util.ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean escape = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (escape) {
                current.append(c);
                escape = false;
            } else if (c == '\\') {
                escape = true;
            } else if (c == '/') {
                tokens.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (!current.isEmpty()) {
            tokens.add(current.toString());
        }
        for (int i = 0; i + 1 < tokens.size(); i += 2) {
            tags.put(tokens.get(i), tokens.get(i + 1));
        }
        return tags;
    }

    /**
     * Builds a Swico S1 billing info string truncated safely to the Swiss QR-bill 140-char limit.
     */
    public static String buildSwicoS1(Map<String, String> tags) {
        return buildSwicoS1(tags, null);
    }

    /**
     * As {@link #buildSwicoS1(Map)}, additionally collecting the keys of
     * segments that did not fit the 140-character limit into
     * {@code droppedKeys} (when non-null) so callers can warn instead of
     * dropping billing metadata silently.
     */
    public static String buildSwicoS1(Map<String, String> tags, java.util.List<String> droppedKeys) {
        if (tags == null || tags.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("//S1");
        for (Map.Entry<String, String> entry : tags.entrySet()) {
            String val = entry.getValue();
            if (val == null || val.isBlank()) {
                continue;
            }
            String escaped = val.replace("\\", "\\\\").replace("/", "\\/");
            String segment = "/" + entry.getKey() + "/" + escaped;
            if (sb.length() + segment.length() <= 140) {
                sb.append(segment);
            } else if (droppedKeys != null) {
                droppedKeys.add(entry.getKey());
            }
        }
        return sb.length() > 4 ? sb.toString() : "";
    }
}
