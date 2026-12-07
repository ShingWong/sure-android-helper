<!-- SPDX-License-Identifier: MIT -->
# Third-party licenses and notices

This page records the dependencies resolved by the M1a source tree. It is an
inventory, not a release NOTICE: M1a publishes no APK, npm tarball, or other
artifact.

## Shipped runtime dependencies

| Dependency | Version | License | Scope |
| --- | --- | --- | --- |
| `androidx.webkit:webkit` | 1.14.0 | Apache-2.0 | Hardened WebView, asset loader, message listener |
| `androidx.core:core-ktx` | 1.17.0 | Apache-2.0 | `WindowInsetsCompat`, `ContextCompat` |
| Kotlin standard library | 2.1.21 | Apache-2.0 | Kotlin runtime used by the library |

No GMS, Firebase, analytics, telemetry, GPL, LGPL, AGPL, or BusyBox component is
present in the runtime dependency graph.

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
dependency selected by the Android instrumentation runner. M1b must keep the
release NOTICE generation and license scan as a release gate and may revisit
this test-only exception.

## Integrity and reproducibility

`gradle/verification-metadata.xml` pins SHA-256 checksums for every resolved
Gradle artifact. The Gradle wrapper distribution is pinned to 8.11.1 with its
SHA-256 checksum in `gradle/wrapper/gradle-wrapper.properties`. Node
dependencies are pinned by `package-lock.json`.

## Generating a release NOTICE (M1b)

The release pipeline still needs to expand this inventory into a complete
`NOTICE` for the distributed APK, including transitive AndroidX/Apache-2.0
notices. No release artifact is claimed by M1a.
