<!-- SPDX-License-Identifier: MIT -->
# NOTICE

This repository is MIT-licensed. The release workflow copies this file to the
distributed artifact as `NOTICE` and refuses to proceed if it is missing. This
is the M1b inventory; it does not claim a published npm package, a published
APK, or a completed v0.1.0 release.

## First-party

`sure-android-helper` source, tests, scripts, schemas, CLI, and Gradle template
are Copyright the Project Sure contributors and licensed under MIT.

## Shipped runtime dependencies

| Component | Version | License | Notes |
| --- | --- | --- | --- |
| `androidx.webkit:webkit` | 1.14.0 | Apache-2.0 | Hardened WebView, asset loader, message listener |
| `androidx.core:core-ktx` | 1.17.0 | Apache-2.0 | `WindowInsetsCompat`, `ContextCompat`, `FileProvider` |
| `androidx.sqlite:sqlite-bundled` | 2.6.1 | Apache-2.0 | Bundled SQLite 3.50.1 for the `sqlite` capability |
| `dnsjava:dnsjava` | 3.6.3 | BSD-2-Clause | MX/SRV/TXT resolver for the `dns` capability |
| `org.slf4j:slf4j-api` | 1.7.36 | MIT | Transitive from dnsjava; no binding is shipped |
| Kotlin standard library | 2.1.21 | Apache-2.0 | Kotlin runtime used by the library |

The `sure-apk` CLI has zero runtime dependencies. Its schema validator is
first-party code. The Gradle template adds no dependency of its own.

## Build and test dependencies

| Component | Version | License | Notes |
| --- | --- | --- | --- |
| Android Gradle Plugin | 8.10.1 | Apache-2.0 | Build only |
| Gradle | 8.11.1 | Apache-2.0 | Build only |
| TypeScript | 5.8.3 | Apache-2.0 | Development only |
| `@types/node` | 22.15.3 | MIT | Development only |
| JUnit 4 | 4.13.2 | EPL-1.0 | **Test only**; never packaged in the AAR or APK |
| Hamcrest Core | 1.3 | BSD-3-Clause | Test only (JUnit 4 transitive) |
| `androidx.test:runner` | 1.7.0 | Apache-2.0 | Instrumentation only |
| `androidx.test:core` | 1.7.0 | Apache-2.0 | Instrumentation only |
| `androidx.test.ext:junit` | 1.3.0 | Apache-2.0 | Instrumentation only |

JUnit 4's EPL-1.0 is outside the MIT/Apache-2.0/BSD/ISC allow-list. It is a
test-only, non-distributed dependency selected by the Android test runner. This
exception is recorded here and in `docs/licenses.md`; it is not hidden and it
does not apply to the shipped artifact.

## Excluded components

No GPL, LGPL, AGPL, BusyBox, Google Play Services, Firebase, analytics, or
telemetry component is present in the runtime or build graph.

## Release NOTICE process

1. `docs/licenses.md` is the human inventory; this file is the distributed
   notice.
2. Before a release, regenerate/verify the inventory against the resolved Gradle
   and npm graphs.
3. The release workflow copies this file to `dist/NOTICE`, includes it in the
   release assets, and runs the license/notice verification gate.
4. The release remains blocked until physical-arm64 performance evidence and
   owner signing secrets are available.
