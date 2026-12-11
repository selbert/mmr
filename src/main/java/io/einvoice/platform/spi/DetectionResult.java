package io.einvoice.platform.spi;

import io.einvoice.platform.model.DocumentType;

/**
 * Confidence-scored result returned by a FormatCodec during automatic format recognition.
 */
public record DetectionResult(
        FormatId formatId,
        DocumentType documentType,
        double confidence,
        String detectedVersion,
        String reason
) implements Comparable<DetectionResult> {

    public static DetectionResult noMatch(FormatId formatId) {
        return new DetectionResult(formatId, null, 0.0, null, "No signature matched");
    }

    public boolean matched() {
        return confidence > 0.0;
    }

    @Override
    public int compareTo(DetectionResult other) {
        return Double.compare(other.confidence, this.confidence);
    }
}
