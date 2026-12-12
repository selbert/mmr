package io.einvoice.platform.formats.control;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;

/**
 * Structural limits for incoming XML documents, enforced by {@link XmlHelper}
 * before the DOM tree is built. The payload size limit
 * ({@code app.max-payload-bytes}) bounds bytes, but a small payload can still
 * nest elements extremely deep or flood the parser with element nodes, so
 * depth, element count, and text-node length are bounded separately.
 *
 * <p>Configurable in {@code application.properties}:
 * <ul>
 *   <li>{@code app.xml.max-depth} (default {@value #DEFAULT_MAX_DEPTH})</li>
 *   <li>{@code app.xml.max-elements} (default {@value #DEFAULT_MAX_ELEMENTS})</li>
 *   <li>{@code app.xml.max-text-length} (default {@value #DEFAULT_MAX_TEXT_LENGTH})</li>
 * </ul>
 *
 * <p>The defaults comfortably accept real business documents: the bundled
 * samples nest at most 7 levels deep with at most 111 elements and 74
 * characters of text per node. They only bite on pathological input.
 */
public record XmlLimits(int maxDepth, int maxElements, int maxTextLength) {

    public static final int DEFAULT_MAX_DEPTH = 100;
    public static final int DEFAULT_MAX_ELEMENTS = 100_000;
    public static final int DEFAULT_MAX_TEXT_LENGTH = 100_000;

    public static final XmlLimits DEFAULTS =
            new XmlLimits(DEFAULT_MAX_DEPTH, DEFAULT_MAX_ELEMENTS, DEFAULT_MAX_TEXT_LENGTH);

    public XmlLimits {
        if (maxDepth < 1 || maxElements < 1 || maxTextLength < 1) {
            throw new IllegalArgumentException(
                    "XML limits must all be positive: maxDepth=" + maxDepth
                            + ", maxElements=" + maxElements
                            + ", maxTextLength=" + maxTextLength);
        }
    }

    /**
     * Resolves the configured limits, falling back to {@link #DEFAULTS} for
     * any value that is absent, unparsable, or non-positive, and when no
     * MicroProfile Config implementation is present (plain unit tests).
     * Resolved on each parse rather than cached, so configuration changes
     * (including Quarkus test profiles) always take effect.
     */
    public static XmlLimits fromConfig() {
        try {
            Config config = ConfigProvider.getConfig();
            return new XmlLimits(
                    positiveOrDefault(config, "app.xml.max-depth", DEFAULT_MAX_DEPTH),
                    positiveOrDefault(config, "app.xml.max-elements", DEFAULT_MAX_ELEMENTS),
                    positiveOrDefault(config, "app.xml.max-text-length", DEFAULT_MAX_TEXT_LENGTH));
        } catch (Exception e) {
            // No config implementation on the classpath, or a broken value:
            // the safe defaults still apply.
            return DEFAULTS;
        }
    }

    private static int positiveOrDefault(Config config, String key, int defaultValue) {
        try {
            return config.getOptionalValue(key, Integer.class)
                    .filter(value -> value > 0)
                    .orElse(defaultValue);
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
