package io.einvoice.platform.conversion.control;

import io.einvoice.platform.conversion.entity.DetectionResult;
import io.einvoice.platform.conversion.entity.ConversionException;
import io.einvoice.platform.formats.entity.FormatCodec;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;

/**
 * Evaluates all registered FormatCodecs to automatically identify an incoming file's format and document type.
 */
@ApplicationScoped
public class FormatDetector {

    private static final double MIN_ACCEPTANCE_CONFIDENCE = 0.50;

    @Inject
    FormatRegistry registry;

    public record DetectionOutcome(
            DetectionResult bestMatch,
            List<DetectionResult> candidates
    ) {
        public boolean detected() {
            return bestMatch != null && bestMatch.confidence() >= MIN_ACCEPTANCE_CONFIDENCE;
        }
    }

    public DetectionOutcome detect(byte[] rawContent, String fileNameHint) {
        if (rawContent == null || rawContent.length == 0) {
            throw new ConversionException(400, "EMPTY_PAYLOAD", "Input document payload is empty");
        }
        List<DetectionResult> matches = registry.allCodecs().stream()
                .map(codec -> safeDetect(codec, rawContent, fileNameHint))
                .filter(DetectionResult::matched)
                .sorted()
                .toList();

        DetectionResult best = matches.isEmpty() ? null : matches.getFirst();
        return new DetectionOutcome(best, matches);
    }

    public DetectionResult detectOrThrow(byte[] rawContent, String fileNameHint) {
        DetectionOutcome outcome = detect(rawContent, fileNameHint);
        if (!outcome.detected()) {
            throw new ConversionException(422, "UNRECOGNIZED_FORMAT",
                    "Could not automatically recognize document format. Provide an explicit sourceFormat or check the input file.");
        }
        return outcome.bestMatch();
    }

    private DetectionResult safeDetect(FormatCodec codec, byte[] rawContent, String fileNameHint) {
        try {
            DetectionResult result = codec.detect(rawContent, fileNameHint);
            return result != null ? result : DetectionResult.noMatch(codec.descriptor().id());
        } catch (ConversionException e) {
            // Structured rejections (XML limits, DOCTYPE/XXE) must surface
            // with their own status/code, not as UNRECOGNIZED_FORMAT.
            throw e;
        } catch (Exception e) {
            return DetectionResult.noMatch(codec.descriptor().id());
        }
    }
}
