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
    void defaultLimitIsTenMebibytes() {
        assertEquals(10L * 1024 * 1024, PayloadSizeLimit.DEFAULT_MAX_PAYLOAD_BYTES);
    }
}
