package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionException;

/**
 * Enforces the maximum allowed document payload size, before any detection,
 * parsing, or conversion work happens. Plain Java with no CDI dependency, so
 * it can be unit-tested without Quarkus. The limit is configured with
 * {@code app.max-payload-bytes} (default 10 MiB, see application.properties).
 */
public final class PayloadSizeLimit {

    /** Default limit: 10 MiB. */
    public static final long DEFAULT_MAX_PAYLOAD_BYTES = 10L * 1024 * 1024;

    private PayloadSizeLimit() {
    }

    /** Checks the size of a raw payload; a {@code null} payload is treated as empty. */
    public static void check(byte[] payload, long maxBytes) {
        check(payload == null ? 0L : (long) payload.length, maxBytes);
    }

    /** Throws HTTP 413 {@code PAYLOAD_TOO_LARGE} when {@code sizeBytes} exceeds the limit. */
    public static void check(long sizeBytes, long maxBytes) {
        if (sizeBytes > maxBytes) {
            throw new ConversionException(413, "PAYLOAD_TOO_LARGE",
                    "Payload of " + sizeBytes + " bytes exceeds the maximum allowed size of "
                            + maxBytes + " bytes (app.max-payload-bytes)");
        }
    }
}
