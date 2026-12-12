package io.einvoice.platform.conversion.boundary;

import io.quarkus.test.junit.QuarkusIntegrationTest;

/**
 * Runs the full 7x7 HTTP E2E conversion matrix, 6-hop chain, Swico S1 recovery,
 * alias handling, and multipart upload tests against the real packaged Quarkus 4 application
 * (started via {@code ./mvnw verify -DskipITs=false}).
 */
@QuarkusIntegrationTest
class PackagedPlatformIT extends FullMatrixE2ETest {
}
