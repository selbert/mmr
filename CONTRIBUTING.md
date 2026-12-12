# Contributing to mmr

## Prerequisites

- Java 25 (Temurin) and Maven (the `mvnw` wrapper is included; it is committed without the executable bit, mode 100644, so invoke it as `bash ./mvnw`)
- Docker, only if you want to build the container images

## Build and test

```bash
bash ./mvnw test                              # unit + REST/E2E tests
bash ./mvnw verify -DskipITs=false           # also runs PackagedPlatformIT (full 7x7 matrix)
bash ./mvnw quarkus:dev                       # dev mode with hot reload + Swagger UI
```

CI (`.github/workflows/ci.yaml`) runs the same `verify` on every push and pull
request to `main`, and builds the JVM and native Docker images on `main` and
version tags.

## Architecture (BCE)

The code follows Boundary-Control-Entity: components named after domain
concepts under `io.einvoice.platform`, each with `boundary`, `control`
and/or `entity` packages as needed, dependencies downward only
(boundary → control → entity). `conversion` is the business component with
the REST boundary; `documents` (canonical model, entity only), `formats`
(codec contracts and codecs) and `validation` (validators) are realization
packages without a boundary. No generic technical package names (`api`,
`model`, `dto`, `spi`, `engine`, …). See `AGENTS.md` and each component's
`package-info.java`.

## Adding a format

1. Create a new `@ApplicationScoped` codec implementing `FormatCodec` in
   `src/main/java/io/einvoice/platform/formats/control/`, with a
   `FormatDescriptor` declaring its `FormatId`, aliases, supported document
   types and capabilities. No changes to `FormatRegistry`, `FormatDetector`,
   `ConversionEngine` or `ConversionResource` are required — codecs are
   auto-discovered via CDI.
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
- Squash-merge pull requests, with the pull-request title written as a
  Conventional Commit (see below): the squash commit on `main` is what the
  release automation reads.

## Conventional Commits

Commit messages (and squash-merge pull-request titles) follow
[Conventional Commits](https://www.conventionalcommits.org/):

```
<type>[optional scope]: <description>

[optional body]

[optional footer(s)]
```

Types used in this project:

| Type       | Meaning                                   | Version bump |
| ---------- | ----------------------------------------- | ------------ |
| `feat`     | New feature                               | minor        |
| `fix`      | Bug fix                                   | patch        |
| `perf`     | Performance improvement                   | patch        |
| `refactor` | Code change that neither fixes nor adds   | none         |
| `docs`     | Documentation only                        | none         |
| `test`     | Tests only                                | none         |
| `build`    | Build system or dependencies              | none         |
| `ci`       | CI configuration                          | none         |
| `chore`    | Anything else                             | none         |

A breaking change is marked with `!` after the type/scope
(`feat(api)!: …`) or a `BREAKING CHANGE:` footer, and bumps the major
version. Examples:

```
feat(order): add UBL Order codec
fix(swiss-qr): reject missing IBAN instead of inventing one
feat(api)!: rename detection response field formatId to format
docs: document payload limit
```

## Versioning and releases

Versions follow [Semantic Versioning](https://semver.org/). Release
automation via [Release Please](https://github.com/googleapis/release-please)
is **prepared but not yet live**: `release-please-config.json` and
`.release-please-manifest.json` are committed, but
`.github/workflows/release-please.yaml` does not exist yet. It must be
added manually by the maintainer via the GitHub web UI (the Muse GitHub
App lacks the `workflows` permission and cannot push workflow files).
Until that workflow lands, no release pull request is maintained, no
version tag exists, and the project is pre-release. The first release is
expected to be `v1.0.0`.

The version string is **single-sourced from `pom.xml`**: its `<version>`
(currently `1.0.0-SNAPSHOT`) is the only hand-written copy. Maven resource
filtering stamps it into `application.properties`, so the Quarkus
application version and the OpenAPI document's `info.version` always match
the artifact being built, and the Release Please Maven release type only
has to bump `pom.xml` (no `extra-files` needed). The manifest's `0.0.0`
is not a version the project ever shipped: it is the Release Please
bootstrap sentinel meaning "nothing released yet", which together with
`initial-version: 1.0.0` in the config makes the first release pull
request propose `1.0.0`. Do not "align" the manifest to the pom version —
that would make the first release bump past `1.0.0` instead.

Once the workflow is in place, the intended process is:

1. Conventional Commits landing on `main` are collected by Release Please,
   which opens (and keeps updating) a **release pull request** proposing the
   next version, the `CHANGELOG.md` entry, and the `pom.xml` version bump
   (Maven release type).
2. Merging the release pull request creates the `vX.Y.Z` tag and the GitHub
   Release. Nothing is tagged or published before that merge, so a release
   is always a deliberate, reviewable step.
3. The CI workflow builds and pushes the JVM and native Docker images for
   `v*` tags, so a release also publishes versioned images
   (`ghcr.io/selbert/mmr:vX.Y.Z`, `ghcr.io/selbert/mmr:native-vX.Y.Z`).

Notes:

- Between releases `pom.xml` will carry the last released version (Release
  Please does not re-add `-SNAPSHOT`); the release pull request is the only
  place the version changes. Do not bump the version or edit `CHANGELOG.md`
  by hand.
- Tags created with the default `GITHUB_TOKEN` do not trigger other
  workflows, so the Docker images for a release tag would not build
  automatically. To avoid that, create a fine-grained personal access token
  (contents and pull-requests write on this repository) and store it as the
  `RELEASE_PLEASE_TOKEN` Actions secret; the release workflow uses it when
  present and falls back to `GITHUB_TOKEN` otherwise.
- Without that secret there is currently **no complete manual fallback**:
  running the CI workflow manually (`workflow_dispatch`) builds only the
  native image (tagged `native-sha-<short>` off `main`); the JVM Docker job
  runs only on pushes to `main` and `v*` tags, so a manual dispatch never
  publishes the versioned JVM image. Use the `RELEASE_PLEASE_TOKEN` secret
  for versioned release images.

## Dependency updates

[Mend Renovate](https://www.mend.io/renovate/) is active on this repository
(`renovate.json`, currently the `config:recommended` preset) and proposes
dependency update pull requests (Maven dependencies, GitHub Actions,
Docker base images). Automerge for patch/minor updates once CI is green is
planned configuration tuning and is **not live yet**; major updates and
Quarkus platform updates remain manual-review merges.
