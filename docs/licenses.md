<!-- SPDX-License-Identifier: MIT -->
# Third-party licenses and notices

This page records the dependencies resolved by the M1a/M1b source tree. It is
the human inventory; [`../NOTICE.md`](../NOTICE.md) is the distributed release
NOTICE. M1b ships CLI/schema/template/release scaffolding only: no npm
publication, tagged release, or published APK is claimed.

## Shipped runtime dependencies

| Dependency | Version | License | Scope |
| --- | --- | --- | --- |
| `androidx.webkit:webkit` | 1.14.0 | Apache-2.0 | Hardened WebView, asset loader, message listener |
| `androidx.core:core-ktx` | 1.17.0 | Apache-2.0 | `WindowInsetsCompat`, `ContextCompat`, `FileProvider` |
| `androidx.sqlite:sqlite-bundled` | 2.6.1 | Apache-2.0 | Bundled SQLite 3.50.1 for the `sqlite` capability |
| `dnsjava:dnsjava` | 3.6.3 | BSD-2-Clause | MX/SRV/TXT resolver for the `dns` capability |
| `org.slf4j:slf4j-api` | 1.7.36 | MIT | Transitive from dnsjava; no binding is shipped |
| Kotlin standard library | 2.1.21 | Apache-2.0 | Kotlin runtime used by the library |

No GMS, Firebase, analytics, telemetry, GPL, LGPL, AGPL, or BusyBox component is
present in the runtime dependency graph. The `sure-apk` CLI has zero runtime
dependencies; its JSON-schema validator is first-party code. The Gradle template
adds no dependency of its own; it consumes `packages/android-runtime`.
`dnsjava` is BSD-2-Clause and `slf4j-api` is MIT; neither adds a logging binding
to the shipped app.

## Development and test dependencies

| Dependency | Version | License | Scope |
| --- | --- | --- | --- |
| TypeScript | 5.8.3 | Apache-2.0 | Dev only |
| `@types/node` | 22.15.3 | MIT | Dev only |
| JUnit 4 | 4.13.2 | EPL-1.0 | Test only; never packaged in the AAR |
| Hamcrest Core | 1.3 | BSD-3-Clause | Test only (JUnit 4 transitive) |
| `androidx.test:runner` | 1.7.0 | Apache-2.0 | Instrumentation only |
| `androidx.test:core` | 1.7.0 | Apache-2.0 | Instrumentation only |
| `androidx.test.ext:junit` | 1.3.0 | Apache-2.0 | Instrumentation only |
| Android Gradle Plugin | 8.10.1 | Apache-2.0 | Build only |
| Gradle | 8.11.1 | Apache-2.0 | Build only |

JUnit 4's EPL-1.0 is recorded explicitly because it is outside the
MIT/Apache-2.0/BSD/ISC allow-list. It is a test-only, non-distributed
dependency selected by the Android instrumentation runner. M1b keeps the
release NOTICE generation and license scan as a release gate and does not hide
this exception: it is listed in `NOTICE.md` as **test only** and must not appear
in the shipped APK/AAR graph.

## Integrity and reproducibility

`gradle/verification-metadata.xml` pins SHA-256 checksums for every resolved
Gradle artifact. The Gradle wrapper distribution is pinned to 8.11.1 with its
SHA-256 checksum in `gradle/wrapper/gradle-wrapper.properties`. Node
dependencies are pinned by `package-lock.json`. The `sure-apk` CLI uses no
third-party runtime package.

## Release NOTICE process (M1b scaffolding)

1. `docs/licenses.md` (this page) is the human inventory.
2. `NOTICE.md` is the distributed notice; it records first-party MIT, the
   shipped AndroidX/Kotlin components, build/test-only dependencies, and the
   test-only JUnit exception.
3. `.github/workflows/release.yml` copies `NOTICE.md` to `dist/NOTICE`, includes
   it in release staging, and runs `npm run verify`, which checks the NOTICE
   inventory and the license policy.
4. Before a real release the resolved Gradle/npm graphs must be regenerated
   against this inventory, and any new transitive Apache-2.0 notice expanded
   into the distributed NOTICE.
5. The release remains **BLOCKED** on physical-arm64 performance evidence and
   owner signing secrets. No release artifact is claimed by this branch.
