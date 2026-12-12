# E-Invoice & Business Document Converter Platform

[![CI](https://github.com/selbert/mmr/actions/workflows/ci.yaml/badge.svg)](https://github.com/selbert/mmr/actions/workflows/ci.yaml)

A **Java 25** & **Quarkus 4.0** platform that automatically recognizes incoming electronic invoices and converts them to an equivalent document in any supported target format via an EN 16931-inspired canonical hub-and-spoke model — with transparent loss-of-fidelity diagnostics and first-class extensibility for **Orders** and future business documents.

## Supported Formats

| Format ID | Aliases | Standard / Structure | Media Type |
| --- | --- | --- | --- |
| `YELLOWBILL_2` | `yb2`, `yellowbill2` | PostFinance Yellowbill 2.0 (`ybInvoice 2.0.5`: `/Envelope/Body/Bill`) | `application/xml` |
| `YELLOWBILL_3` | `yb3`, `yellowbill3` | PostFinance Yellowbill 3.0 (`ybInvoice 3.0.1`: `/Envelope/Body/Invoice`) | `application/xml` |
| `UBL_21` | `ubl`, `ubi`, `peppol` | OASIS UBL 2.1 Invoice & CreditNote (Peppol BIS Billing 3.0 / EN 16931) | `application/xml` |
| `UBL_ORDER` | `ubl_order`, `peppol_order` | OASIS UBL 2.1 Order (Peppol BIS Ordering 3.0) — the first `ORDER` document format | `application/xml` |
| `ZUGFERD_CII` | `zugferd`, `facturx`, `cii` | UN/CEFACT Cross-Industry Invoice D16B (ZUGFeRD 2.x / Factur-X / XRechnung) | `application/xml` |
| `SAP_IDOC_INVOIC` | `idoc`, `invoic02` | SAP IDoc `INVOIC02` / `INVOIC01` XML (`EDI_DC40`, `E1EDK*`, `E1EDP*`, `E1EDS01`) | `application/xml` |
| `UNEDIFACT_INVOIC` | `unedi`, `edifact` | UN/EDIFACT `INVOIC` (`D:96A:UN` / `D:01B:UN`) | `application/edifact` |
| `SWISS_QR_BILL` | `qrbill`, `spc` | SIX Swiss QR-bill `SPC 0200` (QR-IBAN/QRR Mod-10, SCOR ISO 11649, Swico S1) | `text/plain` |

## Architecture

The code follows the **Boundary-Control-Entity (BCE)** schema: the unit of
organization is the business component, named after a domain concept, with
packages `io.einvoice.platform.[component].[boundary|control|entity]` and
dependencies pointing downward only (boundary → control → entity).

| Component | Kind | Responsibility |
| --- | --- | --- |
| `conversion` | business component | The only entry point from outside: REST boundary (`ConversionResource`, request/response types, exception mappers), conversion pipeline control (engine, format detection, registry, capability-loss analysis, post-conversion verification), and conversion entities (results, diagnostics). |
| `documents` | realization package, entity only | The canonical hub model: sealed `BusinessDocument` hierarchy permitting `CanonicalInvoice` and `CanonicalOrder`, sharing `Party`, `PostalAddress`, `TaxSubtotal`, `AllowanceCharge`, `MonetaryTotals`, `PaymentMeans`, and `PaymentTerms` records. Depends on nothing else. |
| `formats` | realization package | Wire-format knowledge: entity contracts (`FormatCodec`, `FormatId`, `FormatDescriptor`, `FormatCapability`, `DocumentValidator`) and one codec per format in control, auto-discovered via CDI by `FormatRegistry`. |
| `validation` | realization package, control only | Business-rule validation of canonical documents (`InvoiceValidator`, `OrderValidator`): EN 16931 math, IBAN Mod-97, QRR Mod-10 recursive, and ISO 11649 SCOR checks. |

Conversion pipeline (in `conversion.control`):

  1. `FormatDetector` — confidence-scored content inspection across all registered codecs
  2. `FormatCodec.parse(...)` — transforms raw wire format into the canonical model
  3. `DocumentValidator` (`InvoiceValidator`, `OrderValidator`) — EN 16931 math, IBAN Mod-97, QRR Mod-10 recursive, and ISO 11649 SCOR checks
  4. `CapabilityLossAnalyzer` — compares populated source fields against target format capabilities and emits structured `WARNING`/`INFO` diagnostics
  5. `FormatCodec.serialize(...)` — produces the target format (synthesizing a summary line item when the source has none; payment references are never invented — a Swiss QR-bill without a valid IBAN/QRR/SCOR is rejected)
- **No silent numeric defaults**: a missing amount, price, quantity or tax rate is preserved as `null` in the canonical model and reported as a `MISSING_NUMERIC_VALUE` warning on parse; when a target format forces a derived/default value (0.00, quantity 1) that is reported as `MISSING_VALUE_DEFAULTED`. Genuine zero values do not warn. Yellowbill 3 carries document- and line-level allowances/charges in detail (`AllowanceCharge` elements), not just Summary totals.

### Orders

Orders are no longer just an extension point: `UBL_ORDER` (OASIS UBL 2.1 Order, Peppol BIS Ordering 3.0) is a first-class format. It auto-detects `Order` documents, parses them into `CanonicalOrder`, and converts Order → Order through the same pipeline (detection, validation via `OrderValidator`, loss analysis, post-conversion verification). Orders cannot convert to invoice formats (or vice versa): the engine rejects them with `400 TARGET_UNSUPPORTED_DOCUMENT_TYPE`.

### Extending to More Formats

1. `CanonicalOrder`, `OrderLineItem`, `DocumentType.ORDER`, and `OrderValidator` are already part of the core.
2. To add another Order format (e.g. SAP IDoc `ORDERS05`, UN/EDIFACT `ORDERS`, openTRANS), create a new `@ApplicationScoped` codec in `formats.control` implementing `FormatCodec` with `DocumentType.ORDER` in its `FormatDescriptor`. Use a separate `FormatId` (like `UBL_ORDER`) rather than extending an invoice codec, so an Order document is never detected as an Invoice.
3. No changes to `FormatRegistry`, `FormatDetector`, `ConversionEngine`, or `ConversionResource` are required.

## Running Locally

> Note: `mvnw` is committed without the executable bit (mode 100644), so invoke it as `bash ./mvnw`.

```bash
# Run full test suite (includes 7x7 conversion matrix & REST integration tests)
bash ./mvnw test

# Run the full suite including the packaged-application integration tests
bash ./mvnw verify -DskipITs=false

# Start Quarkus 4 dev mode (hot reload + Swagger UI)
bash ./mvnw quarkus:dev
```

Once running:
- **Swagger UI**: http://localhost:8080/q/swagger-ui (dev/test profiles only — not included in production builds)
- **OpenAPI Spec**: http://localhost:8080/q/openapi
- **Health**: http://localhost:8080/q/health

## Security

The API ships **without authentication or authorization**: anyone who can
reach the HTTP port can detect, parse, validate and convert documents.
Swagger UI is only included in the dev/test profiles, but the OpenAPI
document (`/q/openapi`) and the conversion endpoints themselves are exposed
in production. Do not expose the service directly to untrusted networks —
deploy it behind an API gateway or reverse proxy that provides
authentication, authorization, TLS and rate limiting, or restrict it to a
trusted internal network.

## Docker

Pre-built images are published to GitHub Container Registry on every push to `main` and on version tags (`v*`); the native image is only built on `main`, tags, and manual workflow runs, because the GraalVM container build is slow.

| Image | Tag | Description |
| --- | --- | --- |
| `ghcr.io/selbert/mmr` | `latest`, `sha-<short>`, `vX.Y.Z` (on version tags) | JVM (fast-jar) image |
| `ghcr.io/selbert/mmr` | `native-latest`, `native-vX.Y.Z` (on version tags) | GraalVM native image |

```bash
# JVM image
docker run -p 8080:8080 ghcr.io/selbert/mmr:latest

# Native image (fast startup, low memory)
docker run -p 8080:8080 ghcr.io/selbert/mmr:native-latest

# Health check
curl http://localhost:8080/q/health
```

Build the images locally:

```bash
# JVM image (requires a packaged build first)
bash ./mvnw package -DskipTests
docker build -f src/main/docker/Dockerfile.jvm -t ghcr.io/selbert/mmr:latest .

# Native image (GraalVM container build)
bash ./mvnw package -Pnative -Dquarkus.native.container-build=true -DskipTests
docker build -f src/main/docker/Dockerfile.native -t ghcr.io/selbert/mmr:native-latest .
```

## Payload Limit

Incoming documents are limited to **10 MiB** by default. Larger payloads are rejected with HTTP `413 PAYLOAD_TOO_LARGE` before format detection or parsing, on all raw-body endpoints (`/detect`, `/parse`, `/validate`, `/convert`), on the decoded body of `/convert/detailed`, and on uploaded files via `/convert/upload`. Configure the limit in bytes with:

```properties
app.max-payload-bytes=10485760
```

The HTTP layer additionally bounds request bodies before they are
materialized in memory, so the payload limit also bounds memory/disk use:
`quarkus.http.limits.max-body-size=14M` (headroom over the 10 MiB document
limit for Base64 expansion and multipart overhead; the decoded document is
still capped at 10 MiB) and
`quarkus.http.limits.max-multipart-file-size=10M` for a single uploaded
file. Keep these in sync with `app.max-payload-bytes` if you change it.

XML inputs are additionally bounded before DOM parsing to resist
entity-expansion and deeply-nested-document attacks. Documents exceeding
any limit are rejected with HTTP `422 XML_LIMIT_EXCEEDED`:

```properties
app.xml.max-depth=100
app.xml.max-elements=100000
app.xml.max-text-length=100000
```

## REST API Quick Examples

```bash
# List all registered formats and capability flags
curl http://localhost:8080/api/v1/documents/formats

# Auto-detect format of any file
curl -X POST http://localhost:8080/api/v1/documents/detect \
  --data-binary @src/test/resources/samples/sample-yellowbill-3.xml

# Convert directly (auto-detects Yellowbill 3 -> outputs UBL 2.1)
curl -i -X POST "http://localhost:8080/api/v1/documents/convert?targetFormat=UBL_21" \
  --data-binary @src/test/resources/samples/sample-yellowbill-3.xml

# Upload via multipart form and get converted payload + full loss diagnostics + canonical preview
curl -X POST http://localhost:8080/api/v1/documents/convert/upload \
  -F "file=@src/test/resources/samples/sample-ubl-21.xml" \
  -F "targetFormat=SWISS_QR_BILL"
```

## Versioning

This project uses [Semantic Versioning](https://semver.org/) driven by
[Conventional Commits](https://www.conventionalcommits.org/), with
[Release Please](https://github.com/googleapis/release-please) as the
intended automation: `feat` commits bump the minor version, `fix`/`perf`
bump the patch version, and breaking changes (`feat!:` or a
`BREAKING CHANGE:` footer) bump the major version.

**Current state: pre-release, automation not yet live.** The Release Please
configuration (`release-please-config.json`, manifest bootstrapped at
`0.0.0`, initial version `1.0.0`) is committed, but the workflow file
(`.github/workflows/release-please.yaml`) still has to be added manually by
the maintainer via the GitHub web UI, so no release pull request is being
maintained yet and no version tag exists. Until then `pom.xml` and the
Quarkus application version carry `1.0.0-SNAPSHOT` while the OpenAPI
document reports `1.0.0`; aligning these strings is a known follow-up once
Release Please is live. The first release is expected to be `v1.0.0`.
See [CONTRIBUTING.md](CONTRIBUTING.md) for the commit format and the
release process, including the optional `RELEASE_PLEASE_TOKEN` secret.

Dependency updates are proposed by [Mend Renovate](https://www.mend.io/renovate/)
(`renovate.json`, currently the recommended preset). Automerge for
patch/minor updates on green CI is planned configuration tuning and is not
live yet; major and Quarkus updates stay manual.
