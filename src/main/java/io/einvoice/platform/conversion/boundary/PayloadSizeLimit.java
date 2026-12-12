package io.einvoice.platform.conversion.boundary;

import io.einvoice.platform.conversion.entity.ConversionException;

/**
 * Enforces the maximum allowed document payload size, before any detection,
 * parsing, or conversion work happens. Plain Java with no CDI dependency, so
 * it can be unit-tested without Quarkus. The limit is configured with
 * {@code app.max-payload-bytes} (default 10 MiB, see application.properties).
 *
 * <p>This is the second line of defence: the framework-level
 * {@code quarkus.http.limits.max-body-size} /
 * {@code max-multipart-file-size} settings bound how much is buffered while
 * the request is read, and the pre-checks below reject oversized encoded
 * content before it is decoded/materialized. This class then enforces the
 * exact document limit on the decoded bytes.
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

    /**
     * Rejects Base64 content that cannot possibly decode within the limit,
     * before allocating the decoded byte array. A Base64 string of length L
     * decodes to at least {@code L/4*3 - 2} bytes (at most two padding
     * bytes), so this never rejects content that would fit; the exact check
     * still runs on the decoded bytes afterwards.
     */
    public static void checkBase64Length(String base64, long maxBytes) {
        if (base64 == null) {
            return;
        }
        long minDecodedBytes = (long) base64.length() / 4 * 3 - 2;
        check(minDecodedBytes, maxBytes);
    }

    /**
     * Rejects text content that cannot possibly fit within the limit before
     * materializing its UTF-8 bytes: UTF-8 uses at least one byte per char,
     * so a string longer than the limit is always oversized. The exact check
     * still runs on the encoded bytes afterwards.
     */
    public static void checkTextLength(String content, long maxBytes) {
        if (content == null) {
            return;
        }
        check((long) content.length(), maxBytes);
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
