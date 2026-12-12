# AGENTS.md — mmr

E-invoice & business document converter: Java 25 / Quarkus 4, canonical
hub-and-spoke model converting between Yellowbill 2/3, UBL 2.1 (invoice and
order), ZUGFeRD/Factur-X CII, SAP IDoc INVOIC, UN/EDIFACT INVOIC and Swiss
QR-bill.

## Build and test

```bash
bash ./mvnw test                    # unit + REST/E2E tests (mvnw is mode 100644, use bash)
bash ./mvnw verify -DskipITs=false  # also PackagedPlatformIT (full conversion matrix)
bash ./mvnw quarkus:dev             # dev mode + Swagger UI (dev/test only)
```

CI (`.github/workflows/ci.yaml`) runs `verify` on push/PR to `main` and
builds/pushes JVM + native Docker images on `main` and `v*` tags. The Muse
GitHub App has no `workflows` permission: workflow files cannot be pushed by
the agent and must be added/edited by the maintainer via the GitHub web UI.

## Architecture: Boundary-Control-Entity (BCE)

Packages are `io.einvoice.platform.[component].[boundary|control|entity]`.
Components are named after domain concepts; no generic technical names
(`api`, `model`, `dto`, `spi`, `engine`, `format`, `common`, `util`, …) and
no `*Service`/`*Manager`/`*Impl` suffixes. Dependencies point downward only:
boundary → control/entity, control → entity, never upward. Across
components, boundary/control may use another component's control/entity, an
entity only another component's entity; a business component's boundary is
never used by another component.

| Component | Kind | Layers | Responsibility |
| --- | --- | --- | --- |
| `conversion` | business component | boundary, control, entity | Only entry point from outside: REST resource, request/response types, exception mappers (boundary); engine, format detection, registry, loss analysis, post-conversion verification (control); results and diagnostics (entity). |
| `documents` | realization package | entity | Canonical model: `BusinessDocument`, `CanonicalInvoice`, `CanonicalOrder` and their parts. Depends on nothing else. |
| `formats` | realization package | entity, control | Codec contracts and format identity (entity); one codec per wire format plus XML/decimal helpers (control). |
| `validation` | realization package | control | `InvoiceValidator`, `OrderValidator`: business rules over canonical documents, diagnostics only, no mutation. |

Every component has a `package-info.java` (Markdown JavaDoc) stating its
responsibility and design decisions. New code goes in the component that
owns the concept: a new format codec in `formats.control`, a new REST
endpoint in `conversion.boundary`, a new document field in
`documents.entity`, a new business rule in `validation.control`. Tests
mirror the component/layer of the class under test; HTTP end-to-end tests
live in `conversion.boundary`.

## Domain rules

- **Never invent payment data.** Missing IBAN, QR reference, due date or
  amount: fail with a structured `ConversionException` (HTTP 422) or emit a
  `WARNING` diagnostic — never generate placeholder values. Swiss QR-bill
  serialization is fail-closed.
- **No silent numeric defaults.** Missing amounts/rates stay `null` in the
  canonical model with a `MISSING_NUMERIC_VALUE` warning; forced defaults on
  serialize warn as `MISSING_VALUE_DEFAULTED`. Genuine zeros do not warn.
- **Loss is explicit.** Fields a target format cannot carry produce `LOSS_*`
  diagnostics, never silent drops.
- Payload limit 10 MiB (413) and XML depth/element/text limits (422
  `XML_LIMIT_EXCEEDED`) are enforced before parsing; keep them fail-closed.
- The API ships without authentication; Swagger UI is dev/test only. Do not
  expose new endpoints or UI in production without a security decision.

## Commits and releases

Conventional Commits drive automatic semantic versioning via Release Please
(`feat` minor, `fix`/`perf` patch, `feat!:`/`BREAKING CHANGE:` major).
Squash-merge PRs with a conventional title. Do not bump `pom.xml` version or
edit `CHANGELOG.md` by hand; the release PR does both. `pom.xml` is the
single source of the version string: resource filtering stamps it into
`application.properties` (application + OpenAPI version), so never hardcode
a version elsewhere. See CONTRIBUTING.md.
