package io.einvoice.platform.format;

import io.einvoice.platform.format.xml.XmlLimits;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The app.xml.* properties in application.properties must actually reach
 * XmlLimits.fromConfig() inside the running Quarkus application.
 */
@QuarkusTest
class XmlLimitsConfigTest {

    @Test
    void resolvesLimitsFromApplicationProperties() {
        XmlLimits limits = XmlLimits.fromConfig();
        assertEquals(100, limits.maxDepth());
        assertEquals(100_000, limits.maxElements());
        assertEquals(100_000, limits.maxTextLength());
    }
}
