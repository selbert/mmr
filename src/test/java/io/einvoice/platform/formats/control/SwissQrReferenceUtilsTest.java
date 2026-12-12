package io.einvoice.platform.formats.control;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SwissQrReferenceUtilsTest {

    @Test
    void detectsQrIbanVsStandardIban() {
        assertTrue(SwissQrReferenceUtils.isQrIban("CH44 3199 9123 0008 8901 2"));
        assertTrue(SwissQrReferenceUtils.isValidIban("CH4431999123000889012"));

        assertFalse(SwissQrReferenceUtils.isQrIban("CH93 0076 2011 6238 5295 7"));
        assertTrue(SwissQrReferenceUtils.isValidIban("CH9300762011623852957"));
        assertFalse(SwissQrReferenceUtils.isValidIban("CH9300762011623852958"));
    }

    @Test
    void validatesAndGeneratesQrrMod10Recursive() {
        assertTrue(SwissQrReferenceUtils.isValidQrr("21 00000 00003 13947 14300 09017"));
        assertFalse(SwissQrReferenceUtils.isValidQrr("210000000003139471430009018"));

        String generated = SwissQrReferenceUtils.generateValidQrr("INV-2026-1001");
        assertEquals(27, generated.length());
        assertTrue(SwissQrReferenceUtils.isValidQrr(generated));
    }

    @Test
    void validatesAndGeneratesIso11649Scor() {
        assertTrue(SwissQrReferenceUtils.isValidScor("RF18 5390 0754 7034"));
        assertFalse(SwissQrReferenceUtils.isValidScor("RF19539007547034"));

        String generated = SwissQrReferenceUtils.generateValidScor("INV-2026-1001");
        assertTrue(generated.startsWith("RF"));
        assertTrue(SwissQrReferenceUtils.isValidScor(generated));
    }

    @Test
    void infersReferenceTypeOnlyForChecksumValidReferences() {
        assertEquals("QRR", SwissQrReferenceUtils.inferReferenceType("210000000003139471430009017"));
        assertEquals("SCOR", SwissQrReferenceUtils.inferReferenceType("RF18539007547034"));
        assertEquals("SCOR", SwissQrReferenceUtils.inferReferenceType("RF18 5390 0754 7034"));
        // RF prefix alone is not enough: bad check digits stay NON.
        assertEquals("NON", SwissQrReferenceUtils.inferReferenceType("RF19539007547034"));
        // 27 digits alone are not enough either.
        assertEquals("NON", SwissQrReferenceUtils.inferReferenceType("210000000003139471430009018"));
        assertEquals("NON", SwissQrReferenceUtils.inferReferenceType("MULTI-VAT-55"));
        assertEquals("NON", SwissQrReferenceUtils.inferReferenceType(null));
        assertEquals("NON", SwissQrReferenceUtils.inferReferenceType("  "));
    }

    @Test
    void roundTripsSwicoS1TagsIncludingEscapedSlashes() {
        Map<String, String> input = new LinkedHashMap<>();
        input.put("10", "INV/2026/001");
        input.put("11", "261115");
        input.put("30", "102673831");
        input.put("32", "8.1");
        input.put("40", "0:30");

        String encoded = SwissQrReferenceUtils.buildSwicoS1(input);
        assertTrue(encoded.startsWith("//S1/"));
        assertTrue(encoded.length() <= 140);

        Map<String, String> decoded = SwissQrReferenceUtils.parseSwicoS1(encoded);
        assertEquals("INV/2026/001", decoded.get("10"));
        assertEquals("261115", decoded.get("11"));
        assertEquals("102673831", decoded.get("30"));
        assertEquals("8.1", decoded.get("32"));
        assertEquals("0:30", decoded.get("40"));
    }
}
