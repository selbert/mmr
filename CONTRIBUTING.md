# Contributing to mmr

## Prerequisites

- Java 25 (Temurin) and Maven (the `./mvnw` wrapper is included)
- Docker, only if you want to build the container images

## Build and test

```bash
./mvnw test                              # unit + REST/E2E tests
./mvnw verify -DskipITs=false           # also runs PackagedPlatformIT (full 7x7 matrix)
./mvnw quarkus:dev                       # dev mode with hot reload + Swagger UI
```

CI (`.github/workflows/ci.yaml`) runs the same `verify` on every push and pull
request to `main`, and builds the JVM and native Docker images on `main` and
version tags.

## Adding a format

1. Create a new `@ApplicationScoped` class implementing `FormatCodec` in
   `src/main/java/io/einvoice/platform/format/…`, with a `FormatDescriptor`
   declaring its `FormatId`, aliases, supported document types and capabilities.
   No changes to `FormatRegistry`, `FormatDetectionService`, `ConversionEngine`
   or `ConversionResource` are required — codecs are auto-discovered via CDI.
2. Add a sample under `src/test/resources/samples/` and cover the new format in
   the conversion matrix tests.
3. Never invent payment data: if a target format needs an IBAN, a QR reference
   or a due date that the source document does not carry, fail with a structured
   `ConversionException` (HTTP 422) or emit a `WARNING` diagnostic — do not
   generate placeholder values.
4. Preserve what the format can express (e.g. payment terms) and warn, via a
   `LOSS_*` diagnostic, about fields a target format genuinely cannot carry.

## Pull requests

- Keep PRs focused on one change; update the tests that cover the behaviour
  you touch and the README when user-facing behaviour changes.
- The full test suite must pass in CI before merging.
