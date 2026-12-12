package io.einvoice.platform.conversion.boundary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Guards the single-source version rule: {@code pom.xml} is the only place a
 * version string is written by hand, and Maven resource filtering stamps it
 * into {@code application.properties}. This test reads the filtered classpath
 * resource, so it fails if filtering breaks (placeholder survives), if the
 * Quarkus application version and the OpenAPI info-version drift apart, or
 * if either stops looking like a semantic version.
 */
class VersionSingleSourceTest {

    @Test
    void applicationAndOpenApiVersionsMatchAndAreFiltered() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
            assertNotNull(in, "application.properties must be on the classpath");
            properties.load(in);
        }

        String applicationVersion = properties.getProperty("quarkus.application.version");
        String openApiVersion = properties.getProperty("quarkus.smallrye-openapi.info-version");

        assertNotNull(applicationVersion, "quarkus.application.version must be set");
        assertEquals(applicationVersion, openApiVersion,
                "OpenAPI info-version must equal the application version (both from pom.xml)");
        assertTrue(applicationVersion.matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?"),
                "version must be filtered from pom.xml, not a placeholder: " + applicationVersion);
    }
}
