<!-- SPDX-License-Identifier: MIT -->
# sure-android-helper

Generic, MIT-licensed Android packaging and platform-host plumbing for Project
Sure web/WASM applications. It turns a built web app into a **standalone,
sideloadable Android APK** that runs directly on the phone:

- **No VPN tunnel** — no Tailscale, WireGuard, SSH tunnel, or `adb reverse`.
- **No remote host service** — no desktop/server daemon required.
- **No Termux dependency** — the APK is the client.
- **No product logic** — the helper knows nothing about email, IMAP, SMTP,
  threads, drafts, terminals, xterm, PTYs, or SSH. Product adapters live in the
  product repositories.

> **Status: M1a core foundation.** The branch `feat/m1a-core` contains the
> hardened WebView shell, origin-pinned bridge router, zero-dependency
> `bridge-js` client, JVM/emulator test harness, and CI. There is still no
> published npm package, no APK, and no M1b native ports or `sure-apk` CLI.
> `BUILD-PLAN.md` remains the authoritative plan.

## Why this exists

A browser cannot open raw TCP/TLS sockets, and a phone has no local Sure host.
The existing browser client therefore depends on a loopback relay or a hosted
bridge. `sure-android-helper` supplies the missing generic host pieces inside an
APK:

- a hardened WebView shell for the product's built UI and `core.wasm`;
- a bounded JS ↔ native bridge;
- generic native ports for TCP/TLS, DNS, HTTP, keystore-backed secrets, and
  SQLite;
- release mechanics: a `sure-apk` CLI, signing, APK verification, and a
  user-confirmed updater.

The helper is the Android twin of
[`@shing.wong/sure-wasm-helper`](https://github.com/ShingWong/sure-wasm-helper):
generic platform plumbing, no domain logic.

## What it is not

- Not a mail client, terminal, or SSH client.
- Not a Google Play / GMS / Firebase app. No Play Services, no telemetry.
- Not a silent updater. Android requires user confirmation unless the device is
  managed; updates are verified and user-confirmed.
- Not a Termux replacement for arbitrary Linux packages.
- Not an iOS or desktop packaging tool.

## Planned packages (`v0.1.0`)

| Package / path | Purpose |
| --- | --- |
| `packages/bridge-js` | Zero-dependency TypeScript client SDK for the native bridge: RPC, binary/base64 negotiation, TCP/TLS, DNS, HTTP, Keystore, SQLite, lifecycle, updater. |
| `packages/android-runtime` | Reusable Kotlin library: hardened `SureWebViewActivity`, origin-checked `BridgeRouter`, `TcpTlsPort`, `DnsPort`, `HttpPort`, `KeystorePort`, M0-selected `SqlitePort`, `ForegroundKeeper`, `ApkUpdater`, `PluginRegistry`. |
| `packages/cli` | `sure-apk` CLI: `init`, `build`, `sign`, `manifest`, `merge-manifest`, `verify`; schema/version checks; reuses the `sure-wasm-helper` release-manifest module. |
| `template/` | Minimal pinned Gradle app template hydrated by `sure-apk`. |
| `schema/sure-apk.schema.json` | Canonical consumer manifest schema with `--check`. |

The Kotlin library ships as source inside the npm tarball so consumers install
one npm dependency. AndroidX/Kotlin artifacts are still resolved from Google
Maven / Maven Central and are pinned with Gradle dependency verification.

## Consumer contract

A product provides a `sure-apk.json` manifest plus its built assets:

```json
{
  "appName": "Example App",
  "appId": "com.example.sureapp",
  "versionSource": "package.json",
  "versionCodeFormula": "semver-monotonic",
  "assetsDir": "dist/web",
  "requiredAssets": ["index.html", "app.js"],
  "icon": "assets/icon.png",
  "minSdk": 29,
  "compileSdk": 36,
  "targetSdk": 36,
  "abiFilters": ["arm64-v8a", "x86_64"],
  "capabilities": ["keystore", "tcp-tls", "dns", "http", "sqlite", "updater"],
  "fgsType": null,
  "flagSecure": "sensitive",
  "updateUrl": "https://example.com/sure-app/latest.json",
  "plugins": []
}
```

Capabilities decide the generated permissions and runtime registration:
`keystore`, `sqlite`, `tcp-tls`, `dns`, `http`, `foreground-service`, and
`updater`. Least privilege is the default; the full matrix is in
[`BUILD-PLAN.md`](BUILD-PLAN.md).

## Security model

The short version:

- UI assets are served only through AndroidX `WebViewAssetLoader` on
  `https://appassets.androidplatform.net/`, never `file://`.
- File/content access, universal file-URL access, mixed content, remote
  navigation, camera/mic/geolocation, and release WebView debugging are denied.
- The bridge is registered with `WebViewCompat.addWebMessageListener`, scoped to
  the app origin, and every message is checked against `sourceOrigin`.
- WebView TLS errors always cancel. Raw `SSLSocket` traffic enforces SNI,
  hostname verification, strict trust, and STARTTLS byte preservation.
- Secrets are AES-256-GCM encrypted through Android Keystore; passwords never
  appear on CLI argv or in logs.
- `allowBackup="false"`, explicit data-extraction/backup rules, and a
  `FLAG_SECURE` policy keep app data out of backups and screenshots.
- The updater verifies SHA-256, a monotonic `versionCode`, and the signing
  certificate before invoking the user-confirmed `PackageInstaller`.
- No GMS, Firebase, analytics, or remote logging.

Full details, including the at-rest model and key-invalidation policy, will live
in `docs/threat-model.md`.

## Storage

The storage backend is locked by the M0 spike, not assumed:

- **WebView OPFS + sqlite-wasm** only if cross-origin isolation, COOP/COEP,
  `SharedArrayBuffer`, OPFS, the SAH pool, and module workers pass on every
  target WebView.
- **Bundled modern SQLite** (`androidx.sqlite:sqlite-bundled`) if OPFS does not
  pass. Android API-26 **framework** SQLite is explicitly rejected.

The capability floor is modern SQLite: external-content FTS5 plus triggers,
`RETURNING` as row-producing, JSON1, `pragma_*` result sets, multi-statement
DDL, `changes`/`insertId`, and transaction semantics. These are required by Sure
stack stores, not a helper-owned schema. The native port must match the
consumer's store RPC contract; conformance and `node:sqlite` parity tests run
against the real consumer store.

## Roadmap

| Stage | Deliverable |
| --- | --- |
| **Stage 0** | **Done 2026-12-06.** Governance/spec delta in the owning product repositories and hub registration; authorizes a generic Android host runtime and unblocks the APK. |
| **M0** | **Done 2026-12-06 — GO (conditional).** Phase 0 evidence in `docs/phase0-android-spike.md`: WebView floor, bundled-SQLite conformance, TLS/DNS/HTTP, 20 MiB bridge, IME/rotation/renderer death, 16 KB pages, signed APK install/upgrade/rollback. Locked fallbacks: bundled SQLite, base64 negotiation, `minSdk 29`. Physical-arm64 performance and the updater UI remain open. |
| **M1a** | Hardened WebView shell, bridge router, `bridge-js` core, test harness, CI. **Foundation implemented on `feat/m1a-core`.** |
| **M1b** | Generic native ports, `sure-apk`, signing, docs, npm `v0.1.0`. |
| **M2** | First consumer: `sure-mail` standalone Android APK (`sure-mail` `v0.3.0`). |
| **M3** | Second consumer: `sure-agent-term` standalone Android APK (SSH2 first; optional local PTY only after a separate spike). |

## Target: build an APK (M1b+)

Once the CLI exists, the intended workflow is:

```bash
# in the consumer repository
npx sure-apk init
npx sure-apk build
npx sure-apk sign            # keystore secrets from env/stdin only
npx sure-apk verify
npx sure-apk manifest --apk dist/app-release.apk --tag v0.3.0
```

The released artifact is an APK plus a `latest.json` entry carrying `sha256`,
`size`, `versionCode`, `minSdk`, `abi`, and `signerSha256`, compatible with the
existing Sure release manifests. The shared
`@shing.wong/sure-wasm-helper/manifest` module stays generic and extensible; the
Android-specific fields are defined and validated by this repository.

## Development

Requirements once M1 lands: Node.js `>=22`, JDK 17/21, Android SDK `36`, and a
pinned Gradle/AGP/Kotlin toolchain. The exact versions are recorded in
`docs/compatibility.md` and enforced by Gradle verification metadata.

```bash
npm install
npm run build
npm test
npm run verify          # JS + CLI + Gradle JVM + schema/license/docs gates
npm run verify:docs -- --base <ref>
node scripts/verify.mjs
git config core.hooksPath githooks
```

CI uses the pinned reusable Security gate in
`.github/workflows/ci-gate.yml` (`ShingWong/sure-ci-gate`, pinned by SHA). The
optional `SURE_SECURITY_TOKEN` secret enables the private denylist; without it,
the public structural rules still run.

Android instrumented tests use this repository's own Gradle/AVD harness, with an
API 36 baseline and API 30/33/36 compatibility targets. API 26 on its stock
WebView 69 is recorded as NO-GO in `docs/compatibility.md`. It does not depend
on a consumer repository's test script. Performance numbers are measured on a
physical arm64 device, never on the software emulator.

## Documentation

| Document | Purpose |
| --- | --- |
| [`BUILD-PLAN.md`](BUILD-PLAN.md) | Authoritative design, milestones, locked decisions, M0 matrix. |
| [`BUILD-PLAN-REVIEW.md`](BUILD-PLAN-REVIEW.md) | Independent review and the findings revision 2 addresses. |
| `docs/design.md` | ADRs: origin, bridge, SQLite, TLS, signing, governance/spec alignment. |
| `docs/threat-model.md` | At-rest model, backups, screenshots, key invalidation, logout. |
| `docs/bridge-protocol.md` | Wire contract, binary/base64 negotiation, credits, RPCs. |
| `docs/compatibility.md` | SDK/ABI/WebView/16 KB matrix. |
| `docs/errors.md` | Stable `E_ANDROID_*` codes. |
| `docs/licenses.md` | Third-party inventory and the test-only JUnit exception. |
| `docs/phase0-android-spike.md` | M0 measurements and GO/NO-GO evidence. |

## Planned repository layout (M1+)

```text
BUILD-PLAN.md                 authoritative plan
BUILD-PLAN-REVIEW.md          independent review (kept as the record)
README.md                     this file
AGENTS.md                     repository rules for contributors/agents
LICENSE                       MIT
.github/workflows/ci-gate.yml pinned shared Security gate
.github/workflows/repo-hygiene.yml no-brain guard
schema/sure-apk.schema.json   consumer manifest schema
packages/bridge-js/           browser/WebView client SDK
packages/android-runtime/     Kotlin runtime library
packages/cli/                 sure-apk CLI
template/                     Gradle app template
scripts/                      build, verification, verify:docs and license gates
githooks/                     pre-commit docs/structural checks
docs/                         public contracts and evidence
```

## License

MIT. See [LICENSE](LICENSE) and the generated third-party `NOTICE` process in
`docs/licenses.md`. No GPL/LGPL/AGPL dependencies, including BusyBox.
