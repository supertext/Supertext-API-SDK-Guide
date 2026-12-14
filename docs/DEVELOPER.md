# Developer guide

For people working on this repository. To build an integration, read the [integration guide](integration-guide.md) instead.

## Layout

```
docs/                  integration guide, API reference, this file
spec/                  shared test vectors (JSON) every SDK must pass
spec/v2/               the same for API v2, with Supertext's openapi.json
stand-in/stand-in.mjs  stand-in for the Supertext API (Node, no dependencies)
stand-in/stand-in-v2.mjs  stand-in for API v2 (api-platform.supertext.com)
stand-in/conformance.mjs  runs an SDK's conformance program against the stand-in (--v2: API v2)
sdk/typescript/        npm supertext-sdk
sdk/php/               Packagist supertext/supertext-sdk (composer.json is at the repo root)
sdk/python/            PyPI supertext-sdk (import supertext)
sdk/dotnet/            NuGet Supertext.Sdk
sdk/java/              Maven com.supertext:supertext-sdk
sdk/kotlin/            Maven com.supertext:supertext-sdk-kotlin
```

## How the SDKs stay the same

1. **The spec is the source of truth.** Behaviour is defined by the vectors in [`spec/`](../spec/) (each file's `description` states the rules) and summarised in the integration guide. Every SDK's tests load the vector files directly from `spec/`.
2. **Conformance.** Every SDK has a small conformance program (`examples/conformance.*`): it reads a request as JSON on stdin, calls `translateTexts` against `SUPERTEXT_API_URL`/`SUPERTEXT_API_KEY` and prints the result as JSON. `node stand-in/conformance.mjs -- <program>` runs the scenarios in [`spec/conformance.json`](../spec/conformance.json) against a fresh stand-in each (429 retry, language codes sent as given, key prefix, auth failure, failed translation, file deleted, blank input, a code Supertext doesn't offer, politeness where it isn't offered). API v2 has its own program (`examples/conformance-v2.*`, `ConformanceV2`) and scenarios ([`spec/v2/conformance.json`](../spec/v2/conformance.json)): `node stand-in/conformance.mjs --v2 -- <program>` runs them against `stand-in/stand-in-v2.mjs` (429 retry and `Bearer` prefix, the file fallback for long segments, invalid key, no credit, a pair Supertext rejects, a failed translation, blank input).
3. **Same API, idiomatic names, versioned.** Everything that talks to the API lives in a `v1` namespace (TypeScript `supertext-sdk/v1` / `v1.…`, PHP `Supertext\Sdk\V1`, Python `supertext.v1`, .NET `Supertext.Sdk.V1`, Java and Kotlin `com.supertext.sdk.v1`); only the SDK version (`SDK_VERSION`, `SdkInfo`), the generic HTTP layer and the translation files (`TranslationFiles`: TypeScript `supertext-sdk`, PHP `Supertext\Sdk\Files`, Python `supertext.files`, .NET `Supertext.Sdk.Files`, Java and Kotlin `com.supertext.sdk.files`; they don't call the API) are outside it. API v2 (Supertext's platform API, `https://api-platform.supertext.com/v1/`) is in a `v2` namespace next to it (TypeScript `supertext-sdk/v2`, PHP `Supertext\Sdk\V2`, Python `supertext.v2`, .NET `Supertext.Sdk.V2`, Java and Kotlin `com.supertext.sdk.v2`) with its vectors in `spec/v2/`; it reuses v1's `Segment`, `Politeness`, `Languages`, `HtmlDocument` (for the file fallback), the retry delays and `ApiKeyCheck`, and has its own client, error type (codes in `spec/v2/errors.json`) and webhook check. Inside v1: `translateTexts`, `translateHtml`, the single steps, `getFeatures`, `Languages`, `HtmlDocument`, one error type with the fixed string codes, and the review service's `pendingCorrections`/`acknowledgeCorrections` (`Correction`). The translation files have their own error type (`invalid_job`, `invalid_file`, `missing_metadata`, `too_large`). Durations are milliseconds in TypeScript and seconds (or `TimeSpan`/`Duration`) elsewhere; the defaults are the same (poll 2 s, timeout 180 s, request timeout 30 s, 4 retries, 900,000 characters per document).
4. **No runtime dependencies** (the .NET SDK uses only the base library, the Kotlin SDK only the Kotlin standard library). Each SDK has an injectable HTTP layer, sleep and clock for tests. The translation files parse XML with a small hand-written parser in every SDK (no DTDs, no recursion), so uploaded files behave the same everywhere and nothing is ever expanded.

To change behaviour: change the vector (or add one), then every SDK and its tests, the guide and `CHANGELOG.md`, in one commit.

## Tests and CI

`.github/workflows/ci.yml` runs per SDK: static checks, unit tests (fake HTTP layer plus the spec vectors), conformance against the stand-in, and a package build. Locally, from the repo root:

| SDK | Commands |
| --- | --- |
| TypeScript | `cd sdk/typescript && npm ci && npm run typecheck && npm test && npm run build`, then `node stand-in/conformance.mjs -- node sdk/typescript/examples/conformance.mjs` and `node stand-in/conformance.mjs --v2 -- node sdk/typescript/examples/conformance-v2.mjs` |
| PHP | `composer install`, `vendor/bin/phpunit -c sdk/php/phpunit.xml.dist`, `vendor/bin/phpstan analyse -c sdk/php/phpstan.neon` (level 8), `node stand-in/conformance.mjs -- php sdk/php/examples/conformance.php`, `node stand-in/conformance.mjs --v2 -- php sdk/php/examples/conformance-v2.php` |
| Python | `cd sdk/python && pip install pytest mypy ruff build && ruff check . && ruff format --check . && mypy --strict && pytest`, then `node stand-in/conformance.mjs -- python3 sdk/python/examples/conformance.py` and `node stand-in/conformance.mjs --v2 -- python3 sdk/python/examples/conformance_v2.py` |
| .NET | `dotnet build sdk/dotnet -warnaserror && dotnet test sdk/dotnet`, `dotnet build sdk/dotnet/examples/Conformance -c Release`, then `node stand-in/conformance.mjs -- dotnet sdk/dotnet/examples/Conformance/bin/Release/net10.0/Conformance.dll`; the same with `examples/ConformanceV2` and `--v2` for API v2. The tests run on .NET 10 and 11 (xUnit v3 on Microsoft.Testing.Platform; the root `global.json` opts `dotnet test` into its runner) |
| Java | `cd sdk/java && mvn -B verify`, then `node ../../stand-in/conformance.mjs -- java -cp target/classes examples/Conformance.java` and `node ../../stand-in/conformance.mjs --v2 -- java -cp target/classes examples/ConformanceV2.java` |
| Kotlin | `cd sdk/kotlin && mvn -B verify`, then `node ../../stand-in/conformance.mjs -- java -cp 'target/classes:target/test-classes:target/lib/*' ConformanceKt`, and with `--v2` and `ConformanceV2Kt` for API v2 (`verify` compiles `examples/Conformance.kt` and `ConformanceV2.kt` with the tests and copies the Kotlin standard library to `target/lib`) |

CI matrix: Node 22/24/26, PHP 8.2–8.6 (plus PHP 8.3 without ext-curl, which only the built-in transport needs), Python 3.11–3.15, .NET 10/11, Java 11/17/21/25 (Java and Kotlin). Minimum versions follow vendor support: a runtime is dropped when it reaches end of life (Java 11 stays while vendors such as Eclipse Temurin still support it).

Nothing in the SDK tests talks to the live API; only the language list check below and the *Live API v2* workflow do. Before a release, run each SDK's conformance program once against the live API with a test key (`SUPERTEXT_API_URL=https://api.supertext.com/v1/`, `SUPERTEXT_API_KEY=…`, a request with a few real sentences on stdin) and check the translations; for API v2 the same with a workspace key and `SUPERTEXT_API_URL=https://api-platform.supertext.com/v1/` (text requests cost credit: keep it short). The *Live API v2* workflow (`.github/workflows/live-v2.yml`, weekly, by hand and on changes to the TypeScript v2 client) runs `scripts/live-v2.mjs` with the secret `SUPERTEXT_API_KEY_V2`: key check, account, features, a quote and one small translation (`SUPERTEXT_API_KEY_V2=… node scripts/live-v2.mjs` after `npm run build` in `sdk/typescript`).

## Code quality and security checks

- **OpenSSF Best Practices badge** ([project 17922](https://www.bestpractices.dev/projects/17922), badge in the README): a self-assessment on bestpractices.dev, edited by Remy's GitHub account. It points to `CONTRIBUTING.md`, `SECURITY.md`, the tests, CI and these checks; when one of them changes, update the answers there too.
- **Security scan** workflow (`.github/workflows/security-scan.yml`; on code changes, pull requests, weekly on Monday and by hand): [Semgrep](https://semgrep.dev) (`p/default`, `p/typescript`, `p/javascript`, `p/php`, `p/python`, `p/csharp`, `p/java`, `p/kotlin`, `p/secrets`, `p/owasp-top-ten`, `p/github-actions`, `p/dockerfile`) fails on any finding. Accepted findings carry a `nosemgrep: <rule> -- <reason>` comment on the line before. Locally: `pipx install semgrep==1.188.0`, then the `semgrep scan` command from the workflow in the repo root.
- **Scorecard** workflow (`.github/workflows/scorecard.yml`; weekly, on every push to `main` and when branch protection changes): [OpenSSF Scorecard](https://scorecard.dev) scores the repo's security practices (pinned actions, token permissions, branch protection, dependency updates, static analysis); findings appear under *Security → Code scanning*, results are published to the public Scorecard API.
- *Checks* workflow (`checks.yml`): actionlint and zizmor lint the workflows on every push and PR; dependency review fails a PR that adds a package with a known vulnerability (moderate or worse).
- *Links* workflow (`links.yml`): lychee checks all Markdown links weekly and when docs change; broken links open or update the issue "Broken links in the docs"; exclusions in `.lycheeignore`.
- PHP: PHPStan level 8 on `sdk/php/src` in CI. Python: `mypy --strict` and ruff. .NET: warnings as errors with nullable reference types. Java: `-Xlint:all -Werror`. Kotlin: explicit API mode (strict) and warnings as errors, compiled for JVM 11 (`-Xjdk-release=11`). TypeScript: `strict` type check.
- GitHub settings (set by Remy's setup script, not in the repo): secret scanning with push protection (a push containing a known token format is rejected; findings under Security → Secret scanning) and CodeQL default setup (findings under Security → Code scanning and as PR comments; CodeQL covers TypeScript, Python, C#, Java and Kotlin here, PHPStan covers PHP).
- Before starting work in this repo, look at its open findings: code scanning alerts, secret scanning alerts, Dependabot PRs and the "Broken links in the docs" issue.

## Dependency updates

Dependabot (`.github/dependabot.yml`) checks npm (`sdk/typescript`), Composer (root), NuGet (`sdk/dotnet`), Maven (`sdk/java`, `sdk/kotlin`) and GitHub Actions weekly and groups minor and patch updates. Python has no pinned dev dependencies (CI installs the current pytest, mypy, ruff). Ignored major updates, because they would drop a supported platform:

- `@types/node`: the TypeScript SDK supports Node 22, so its types must match Node 22 (major updates stay ignored until Node 22 reaches end of life, April 2027).
- `phpunit/phpunit` 12: needs PHP 8.3; the PHP SDK supports 8.2 (end of life 31 December 2026; then PHPUnit 12 can be taken).
- JUnit 6: needs Java 17; the Java and Kotlin SDKs support Java 11.
- Kotlin 2.5 (`org.jetbrains.kotlin:*` ≥ 2.5.0, a minor update, ignored by version): its compiler refuses to run on a JDK older than 17 ([What's new in Kotlin 2.5.0](https://kotlinlang.org/docs/whatsnew25.html), breaking changes; 2.5.20 makes JDK 17 mandatory), and CI builds and tests the Kotlin SDK on Java 11. Taking it means building on JDK 17 (still `-Xjdk-release=11`) and testing the jar on Java 11 separately, or dropping Java 11.

## Releasing

All SDKs share one version. `.github/workflows/release.yml` publishes a GitHub release when the version is officially bumped; never tag or create a release by hand.

1. In `CHANGELOG.md`, move the *Unreleased* entries into a new section `## X.Y.Z — YYYY-MM-DD` below an empty *Unreleased*.
2. Set the same version in `sdk/typescript/package.json` (and `package-lock.json`), `sdk/python/pyproject.toml`, `sdk/dotnet/src/Supertext.Sdk/Supertext.Sdk.csproj`, `sdk/java/pom.xml`, `sdk/kotlin/pom.xml` and the SDK version constants (`sdk/typescript/src/version.ts`, `sdk/php/src/Supertext.php`, `sdk/python/src/supertext/version.py`, `sdk/dotnet/src/Supertext.Sdk/SdkVersion.cs`, `sdk/java/src/main/java/com/supertext/sdk/SdkInfo.java`, `sdk/kotlin/src/main/kotlin/com/supertext/sdk/Sdk.kt`). Composer takes the PHP package version from the Git tag; the constant is what plugins pass to Supertext Plugin Health as `sdkVersion`.
3. Push to `main`. The workflow checks the version files, builds the npm tarball, the Python wheel and sdist, the NuGet package (with `sdk/dotnet/README.md` and the icon `sdk/dotnet/icon.png`; nuget.org shows a new icon only from the version that carries it) and the Java and Kotlin jars, tags `vX.Y.Z` and creates the release with the changelog section and the packages attached (0.x as pre-release).
4. After the release, the workflow publishes the packages. Each job skips a version the registry already has.
   - **PyPI** (job *Publish to PyPI*, environment `pypi`) and **NuGet** (job *Publish to NuGet*, environment `nuget`): trusted publishing, no secrets; the registries trust `release.yml` in this repository. The PyPI publisher and the NuGet policy (owner `remy.blaettler`, package `Supertext.Sdk`) are set up on the registries' sites; if the repository, the workflow file or an environment is renamed, update them there too.
   - **npm** (job *Publish to npm*, environment `npm`): `npm publish` of the release's tarball with provenance, on Node 24 (npm 11.5.1 or later). npm trusted publishing needs the package to exist, so the first version needs the secret `NPM_TOKEN` (a granular token that may publish `supertext-sdk`) in the `npm` environment. After it, add `release.yml` as trusted publisher of `supertext-sdk` on npmjs.com and delete the secret.
   - **Maven Central** (job *Publish to Maven Central*, environment `maven-central`): `mvn -Prelease deploy` in `sdk/java` and `sdk/kotlin`. The `release` profile of both poms adds the sources jar, a javadoc jar (Kotlin: a placeholder from `sdk/kotlin/javadoc`, which Central accepts), signatures (`maven-gpg-plugin` with the `bc` signer, key from the environment) and the upload (`central-publishing-maven-plugin`, `autoPublish`, waits until published). Needs, in the `maven-central` environment: `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` (a user token from central.sonatype.com for the verified namespace `com.supertext`), `MAVEN_GPG_KEY` (an ASCII-armored private key whose public key is on a keyserver such as keys.openpgp.org) and `MAVEN_GPG_PASSPHRASE`. Without them the job only warns. Locally: `mvn -Prelease -Dgpg.skip -DskipTests verify` builds the same jars.
   - **Packagist** (`supertext/supertext-sdk`) reads the Git tags itself; connect the GitHub integration on Packagist so new tags show up without a manual update.
5. To publish an existing release to registries that didn't have it yet (a registry set up later, a failed job), run *Release* by hand (*Run workflow*) with that version: it builds the packages from the tag and runs only the publish jobs.

## API key check and Supertext Plugin Health

Version reports to the [Commando Center](https://github.com/Supertext/PluginHealth-Supertext-Translation) and its ping endpoint are not in this repository: they are **Supertext Plugin Health** (the center's `plugin-health/`, since SDK 0.3.0). The SDK provides what Plugin Health's reporter calls: `checkApiKey()` (`spec/api-key-check.json`), `apiKeyFingerprint` and the version constant. Their names and the check's fields (`status`, `checkedAt`, `httpStatus`, `errorCode`, `fingerprint`) are a contract with Plugin Health: add fields if needed, never rename or remove them.

## Language list check

`.github/workflows/languages.yml` runs `scripts/check-languages.mjs` weekly (Mondays), by hand and when `spec/languages.json` or the check changes. It asks the live API for `GET features` (cost-free, secret `SUPERTEXT_API_KEY`) and compares its sources, targets and politeness support with `spec/languages.json`. Differences go into the job summary and open (or update) the issue *Supertext's language list changed*; the run itself stays green. Locally: `SUPERTEXT_API_KEY=… node scripts/check-languages.mjs`. Without the secret the workflow only warns.

When Supertext adds a language: add it to `spec/languages.json` (`sources`, `targets` with `politeness`, `targetOptions` in English-name order, and vectors where a default or match applies), then to all six SDKs, their tests, the guide and the changelog, release, and bring the new SDK into the plugins: copy it with `scripts/vendor-sdk.sh` in each PHP, npm and Python plugin repo; the .NET plugins (Kentico, Umbraco, Orchard Core) reference the NuGet package `Supertext.Sdk`, so raise their `PackageReference` (Dependabot proposes it without a cooldown). Close the issue once the check is green again.

## Adding a language

Copy the structure of an existing SDK: client with injectable HTTP layer in a `v1` namespace, `Languages`, `HtmlDocument`, error type, tests that load every `spec/*.json` file, a conformance program, a README with the API key links. Add a CI job, a Dependabot entry, a row in the README's SDK table and the version file in `release.yml` → `VERSION_FILES`.
