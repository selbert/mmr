package io.einvoice.platform.formats.control;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CodecUtilsTest {

    @Test
    void parsesPlainDotDecimal() {
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1234.56"));
        assertEquals(new BigDecimal("1234"), CodecUtils.parseDecimal("1234"));
    }

    @Test
    void parsesEuropeanCommaDecimal() {
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1234,56"));
        assertEquals(new BigDecimal("12.34"), CodecUtils.parseDecimal("12,34"));
    }

    @Test
    void parsesEuropeanThousandsWithCommaDecimal() {
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1.234,56"));
        assertEquals(new BigDecimal("1234567.89"), CodecUtils.parseDecimal("1.234.567,89"));
    }

    @Test
    void parsesUsThousandsWithDotDecimal() {
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1,234.56"));
        assertEquals(new BigDecimal("1234567.89"), CodecUtils.parseDecimal("1,234,567.89"));
    }

    @Test
    void parsesRepeatedSeparatorsAsGroupingWhenLastGroupHasThreeDigits() {
        assertEquals(new BigDecimal("1234567"), CodecUtils.parseDecimal("1.234.567"));
        assertEquals(new BigDecimal("1234567"), CodecUtils.parseDecimal("1,234,567"));
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1.234.56"));
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1,234,56"));
    }

    @Test
    void singleCommaWithThreeDigitsKeepsHistoricalDecimalReading() {
        // Ambiguous: "1,234" could be European 1.234 or US thousands 1234.
        // The historical behaviour reads it as a decimal comma (1.234); callers with
        // US-formatted data should use the unambiguous "1,234.00" form.
        assertEquals(new BigDecimal("1.234"), CodecUtils.parseDecimal("1,234"));
        assertEquals(new BigDecimal("1.234"), CodecUtils.parseDecimal("1.234"));
    }

    @Test
    void parsesNegativeZeroAndSwissApostrophe() {
        assertEquals(new BigDecimal("-1234.56"), CodecUtils.parseDecimal("-1.234,56"));
        assertEquals(new BigDecimal("-12.34"), CodecUtils.parseDecimal("-12,34"));
        assertEquals(BigDecimal.ZERO, CodecUtils.parseDecimal("0"));
        assertEquals(new BigDecimal("0.00"), CodecUtils.parseDecimal("0,00"));
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1'234.56"));
        assertEquals(new BigDecimal("1234.56"), CodecUtils.parseDecimal("1 234,56"));
    }

    @Test
    void returnsNullForNullBlankAndUnparseableInput() {
        assertNull(CodecUtils.parseDecimal(null));
        assertNull(CodecUtils.parseDecimal(""));
        assertNull(CodecUtils.parseDecimal("   "));
        assertNull(CodecUtils.parseDecimal("abc"));
        assertNull(CodecUtils.parseDecimal("12.34.56.78x"));
    }

    @Test
    void derivesNetDaysBetweenIssueAndDueDate() {
        assertEquals(30, CodecUtils.netDaysBetween(
                java.time.LocalDate.of(2026, 11, 15), java.time.LocalDate.of(2026, 12, 15)));
        assertEquals(0, CodecUtils.netDaysBetween(
                java.time.LocalDate.of(2026, 11, 15), java.time.LocalDate.of(2026, 11, 15)));
        assertNull(CodecUtils.netDaysBetween(null, java.time.LocalDate.of(2026, 12, 15)));
        assertNull(CodecUtils.netDaysBetween(java.time.LocalDate.of(2026, 11, 15), null));
        assertNull(CodecUtils.netDaysBetween(
                java.time.LocalDate.of(2026, 12, 15), java.time.LocalDate.of(2026, 11, 15)));
    }
}
