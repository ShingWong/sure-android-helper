<!-- SPDX-License-Identifier: MIT -->
# Documentation index

`sure-android-helper` is the generic Android packaging and platform-host twin of
`@shing.wong/sure-wasm-helper`. This page is the map and the honest status of
the current tree.

## Status (M1b CLI/schema/release half)

| Area | State |
| --- | --- |
| M0 evidence | Complete; `docs/phase0-android-spike.md` and `docs/compatibility.md`. |
| M1a shell/bridge | Implemented: hardened WebView, origin-pinned router, `bridge-js`, JVM/emulator tests. |
| Manifest schema | Implemented at `schema/sure-apk.schema.json` with a zero-dependency validator. |
| `sure-apk` CLI | Implemented: `init`, `build`, `sign`, `manifest`, `merge-manifest`, `verify`, `version`. |
| Gradle template | Implemented: neutral, pinned wrapper/AGP/Kotlin, capability-driven manifest hydration. |
| Native ports | **Ports branch owns them** (`KeystorePort`, `TcpTlsPort`, `DnsPort`, `HttpPort`, `SqlitePort`, `ForegroundKeeper`, `ApkUpdater`, `PluginRegistry`). |
| Release workflow | Scaffolding only; tag-only, protected `release` environment, **blocked**. |
| npm publication / tag / published APK | **Not done.** No `v0.1.0` tag, no npm publish, no published APK. |
| Physical-arm64 performance | **OPEN** (physical device required). |
| User-confirmed updater UI | **MANUAL** (headless install checks only). |

## Map

| Document | Purpose |
| --- | --- |
| [`../BUILD-PLAN.md`](../BUILD-PLAN.md) | Authoritative milestones and locked decisions. |
| [`../BUILD-PLAN-REVIEW.md`](../BUILD-PLAN-REVIEW.md) | Review record. |
| [`../README.md`](../README.md) | Public overview and quick start. |
| [`cli.md`](cli.md) | `sure-apk` commands, manifest, capabilities, signing, release. |
| [`design.md`](design.md) | ADRs, including the M1b CLI/template/signing decisions. |
| [`threat-model.md`](threat-model.md) | At-rest model, backups, screenshots, key invalidation, logout. |
| [`bridge-protocol.md`](bridge-protocol.md) | Wire contract, binary/base64, credits, RPCs. |
| [`compatibility.md`](compatibility.md) | SDK/ABI/WebView/16 KB matrix. |
| [`errors.md`](errors.md) | Stable `E_ANDROID_*` codes (owned with the bridge/ports contract). |
| [`licenses.md`](licenses.md) | Permissive policy, inventory, release NOTICE process. |
| [`phase0-android-spike.md`](phase0-android-spike.md) | M0 measurements and GO/NO-GO evidence. |

## Contracts other branches must match

- Manifest fields and capability names are defined by
  `schema/sure-apk.schema.json` and documented in [`cli.md`](cli.md).
- Capability names: `keystore`, `sqlite`, `tcp-tls`, `dns`, `http`,
  `foreground-service`, `updater`.
- Release asset key: `android-apk` under `assets`, with `sha256`, `size`,
  `versionCode`, `versionName`, `minSdk`, `targetSdk`, `abi`, and
  `signerSha256` (plus shared `url`, `build`, `builtAt`).
- New CLI error codes introduced by this branch (to be listed in
  `docs/errors.md` by the ports/bridge owner): `E_ANDROID_CLI_ARG`,
  `E_ANDROID_CLI_IO`, `E_ANDROID_SIGNING`, `E_ANDROID_VERIFY`. Manifest failures
  reuse `E_ANDROID_MANIFEST_INVALID`.
