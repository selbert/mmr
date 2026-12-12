package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Payload size limit: under/at the limit is accepted, over it is rejected
 * with HTTP 413 PAYLOAD_TOO_LARGE. Plain unit test, no Quarkus needed.
 */
class PayloadSizeLimitTest {

    private static final long LIMIT = 1024;

    @Test
    void allowsPayloadUnderTheLimit() {
        assertDoesNotThrow(() -> PayloadSizeLimit.check(new byte[1023], LIMIT));
        assertDoesNotThrow(() -> PayloadSizeLimit.check(1023L, LIMIT));
    }

    @Test
    void allowsPayloadExactlyAtTheLimit() {
        assertDoesNotThrow(() -> PayloadSizeLimit.check(new byte[1024], LIMIT));
        assertDoesNotThrow(() -> PayloadSizeLimit.check(1024L, LIMIT));
    }

    @Test
    void rejectsPayloadOverTheLimitWith413() {
        ConversionException ex = assertThrows(ConversionException.class,
                () -> PayloadSizeLimit.check(new byte[1025], LIMIT));
        assertEquals(413, ex.httpStatus());
        assertEquals("PAYLOAD_TOO_LARGE", ex.errorCode());
    }

    @Test
    void rejectsOversizedLengthWith413() {
        ConversionException ex = assertThrows(ConversionException.class,
                () -> PayloadSizeLimit.check(10L * 1024 * 1024 + 1, PayloadSizeLimit.DEFAULT_MAX_PAYLOAD_BYTES));
        assertEquals(413, ex.httpStatus());
        assertEquals("PAYLOAD_TOO_LARGE", ex.errorCode());
    }

    @Test
    void treatsNullPayloadAsEmpty() {
        assertDoesNotThrow(() -> PayloadSizeLimit.check((byte[]) null, LIMIT));
    }

    @Test
    void rejectsBase64ThatCannotDecodeWithinTheLimitBeforeDecoding() {
        // 2048 Base64 chars decode to at least 1534 bytes > 1024 limit.
        ConversionException ex = assertThrows(ConversionException.class,
                () -> PayloadSizeLimit.checkBase64Length("A".repeat(2048), LIMIT));
        assertEquals(413, ex.httpStatus());
        assertEquals("PAYLOAD_TOO_LARGE", ex.errorCode());
    }

    @Test
    void allowsBase64ThatMayDecodeWithinTheLimit() {
        // 1368 chars decode to at most 1026 and at least 1024 bytes: may fit
        // exactly (with padding), so the pre-check must not reject it; the
        // exact check on decoded bytes decides.
        assertDoesNotThrow(() -> PayloadSizeLimit.checkBase64Length("A".repeat(1368), LIMIT));
        assertDoesNotThrow(() -> PayloadSizeLimit.checkBase64Length(null, LIMIT));
        assertDoesNotThrow(() -> PayloadSizeLimit.checkBase64Length("", LIMIT));
    }

    @Test
    void rejectsTextLongerThanTheLimitBeforeEncoding() {
        // UTF-8 needs at least one byte per char.
        ConversionException ex = assertThrows(ConversionException.class,
                () -> PayloadSizeLimit.checkTextLength("x".repeat(1025), LIMIT));
        assertEquals(413, ex.httpStatus());
        assertEquals("PAYLOAD_TOO_LARGE", ex.errorCode());
        assertDoesNotThrow(() -> PayloadSizeLimit.checkTextLength("x".repeat(1024), LIMIT));
        assertDoesNotThrow(() -> PayloadSizeLimit.checkTextLength(null, LIMIT));
    }

    @Test
    void defaultLimitIsTenMebibytes() {
        assertEquals(10L * 1024 * 1024, PayloadSizeLimit.DEFAULT_MAX_PAYLOAD_BYTES);
    }
}
