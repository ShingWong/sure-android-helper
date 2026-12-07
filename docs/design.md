<!-- SPDX-License-Identifier: MIT -->
# Design decisions — M1a shell and M1b ports/CLI

> **Scope:** this document records what the current tree actually implements:
> the M1a shell/bridge, the M1b native ports and SQLite conformance, and the
> M1b CLI/schema/template/release scaffolding. It does **not** claim an npm
> release, a tag, or a published APK. Those remain blocked as noted.

## 1. Shell boundary

`SureWebViewActivity` is a generic host. It owns a hardened `WebView`, an
asset-loader origin, a bridge router, IME insets, back navigation, and renderer
recovery. It knows nothing about mail, terminals, SSH, or any product schema.
Consumers supply bundled assets under `assets/` and register generic
`BridgeHandler`s (or consumer-local `plugin:<name>` modules).

## 2. Origin pinning

| Layer | Implemented rule |
| --- | --- |
| Asset delivery | `WebViewAssetLoader` on `https://appassets.androidplatform.net/` only |
| Bridge install | `WebViewCompat.addWebMessageListener` with the allowed origin set to the asset origin |
| Per-message check | `sourceOrigin` is re-asserted by `BridgeOriginPolicy` before any dispatch |
| Navigation | only the asset origin loads in the WebView; external `http(s)` opens the system browser |
| Blocked schemes | `javascript:`, `file:`, `content:`, `intent:`, `data:`, `blob:`, and every other non-asset scheme |
| Subresources | non-asset requests receive a `403` instead of reaching the network |

`BridgeOriginPolicy` rejects userinfo, explicit ports, paths, and query/fragment
on an origin, so a lookalike host or `https://host.evil.example` cannot pass.
Unscoped `@JavascriptInterface` is never used.

## 3. WebView hardening

- JavaScript and DOM storage enabled; WebSQL/`databaseEnabled` disabled.
- File access, content access, file-URL access, universal file-URL access, and
  mixed content are disabled. Release builds never enable WebView debugging.
- Every asset-loader response gets:
  - `Content-Security-Policy` with `default-src 'self' 'wasm-unsafe-eval'`, no
    `unsafe-eval`, no remote script, `object-src 'none'`, `base-uri 'none'`,
    `form-action 'none'`, `frame-ancestors 'none'`;
  - `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`;
  - COOP/COEP/CORP same-origin;
  - a Permissions Policy denying geolocation, camera, microphone, USB, payment.
- `onReceivedSslError` always calls `handler.cancel()`.
- Permission requests, file choosers, and geolocation prompts are denied.
- `onRenderProcessGone` removes and destroys the dead `WebView`, closes the
  router, and shows an explicit reload banner. The app does not crash.
- IME insets use `WindowInsetsCompat` on the host view; back navigation prefers
  WebView history and falls back to the activity (including API 33+ back
  dispatch).
- `allowBackup="false"`, `dataExtractionRules`, `fullBackupContent`,
  `network_security_config` with cleartext disabled, and a FileProvider path
  reserved for the M1b updater are declared in the library manifest.

## 4. WebView feature floor

`minSdk` is 29 (the M0-applied fallback). `minSdk` alone is not a WebView
guarantee: `WebViewSupport` checks `WebViewFeature.WEB_MESSAGE_LISTENER` at
runtime. If the provider is too old, the activity replaces its content with an
explicit unsupported screen carrying
`E_ANDROID_WEBVIEW_UNSUPPORTED`; it never partially boots.

`WEB_MESSAGE_ARRAY_BUFFER` is probed separately. Binary support is reported at
handshake but never assumed.

## 5. Wire contract implemented by `bridge-js` and `BridgeRouter`

- Handshake: request `{id, port:"bridge", op:"hello", params}`; response result
  reports `protocol`, `bridgeVersion`, `webviewVersion`, `capabilities`,
  `binarySupported`, `maxFrameBytes` (default 64 KiB), `maxChunkBytes` (default
  64 KiB), and `creditWindowBytes` (default 256 KiB).
- Request: `{id, port, op, params}`.
- Response: `{id, ok:true, result}` or `{id, ok:false, code, message}`.
- Cancel: `{port:"bridge", op:"cancel", params:{target:<id>}}`.
- Close: `{port:"bridge", op:"close"}`.
- Base64 stream chunk: `{port, op:"chunk", params:{handle, seq, dataBase64}}`.
- Binary stream chunk: magic `SU`, version `1`, type `1`, two-byte big-endian
  header length, UTF-8 JSON header `{id?, port, handle, seq}`, then payload.
- Native-to-JS data: a binary frame or an `event:"data"` envelope with
  `params:{handle, seq, dataBase64}`.
- Credit: `{port, op:"credit", params:{handle, bytes}}`.

`bridge-js` exposes one `Uint8Array` write/read API in both modes. A request or
chunk larger than the negotiated payload cap is rejected with
`E_ANDROID_FRAME_TOO_LARGE`; control JSON is capped at twice the payload cap.
`maxFrameBytes` is the payload cap, not an invitation to omit framing bounds:
binary headers are separately limited to 4 KiB.

## 6. Backpressure

Each stream handle has a 256 KiB credit window and a 64 KiB maximum chunk. The
JS writer pipelines chunks while credit is available and pauses at zero. Every
native chunk acknowledgement returns a `credit` delta; the writer resumes and
drains waiters in order. Native-to-JS bytes use the same model in reverse: the
router queues chunks when the outbound window is exhausted and flushes them
when the page sends `credit`.

`writeStream` invokes each chunk's acknowledgement asynchronously, so several
chunks can be in flight up to the window rather than one at a time.

## 7. Stable errors

M1a implements the plan's stable codes used by the shell/bridge:
`E_ANDROID_WEBVIEW_UNSUPPORTED`, `E_ANDROID_ORIGIN_DENIED`,
`E_ANDROID_CAPABILITY_DISABLED`, `E_ANDROID_BRIDGE_CLOSED`,
`E_ANDROID_FRAME_TOO_LARGE`.

M1a additions (documented here so they are not accidental):
`E_ANDROID_BRIDGE_PROTOCOL`, `E_ANDROID_BRIDGE_TIMEOUT`,
`E_ANDROID_BRIDGE_CANCELLED`, `E_ANDROID_INTERNAL`.
Port-specific codes remain reserved in `BridgeErrors` for M1b; M1a ships no
native port implementation.

## 8. Test harness

- `packages/bridge-js/test` runs 35 `node --test` cases against a deterministic
  mock `WebMessagePort`: handshake negotiation, binary and base64 framing,
  credit pause/resume, cancel, oversized frames, error envelopes, and each
  thin client's wire shape.
- `packages/android-runtime/src/test` runs 31 JVM tests for JSON, framing,
  credits, origin policy, and the pure router.
- `packages/android-runtime/src/androidTest` runs 4 emulator smoke tests:
  asset loading + CSP, bridge echo, origin denial, and renderer teardown/reload.
- `.github/workflows/ci.yml` runs Node 22, Gradle JVM tests, and an API 36
  `x86_64` emulator smoke job. Every third-party action is pinned by commit
  SHA. The existing pinned `ci-gate.yml` and `repo-hygiene.yml` are untouched.

Local verification used the M0 toolchain: Gradle 8.11.1, AGP 8.10.1, Kotlin
2.1.21, JDK 17, compile/target SDK 36, `androidx.webkit` 1.14.0,
`androidx.core:core-ktx` 1.17.0. `gradle/verification-metadata.xml` pins
SHA-256 checksums for resolved artifacts.

## 9. Native ports (implemented in M1b)

- `KeystorePort`, `TcpTlsPort`, `DnsPort`, `HttpPort`, `SqlitePort`,
  `ForegroundKeeper`, `ApkUpdater`, and `PluginRegistry` live in
  `packages/android-runtime`; their contracts and limits are in
  [`ports.md`](ports.md).
- Bundled SQLite 3.50.1 passed the v6 DDL/migration/FTS5/`RETURNING`/JSON1
  conformance tests in M0 and the M1b instrumented suite.
- The generated `MainActivity` registers only the manifest's declared
  capabilities through `GenericPorts`; an undeclared port fails closed with
  `E_ANDROID_CAPABILITY_DISABLED`.

Release, signing keys, and physical-device performance remain blocked.

## 10. Known limitations and risks

- JUnit 4.13.2 is test-only (EPL-1.0) and is never packaged in the AAR. The
  permissive-dependency policy still applies to shipped artifacts; this
  test-only exception is recorded rather than hidden.
- Physical-arm64 bridge throughput/latency remains an M0 `OPEN` item. The
  M1a/M1b tests prove functional framing and backpressure, not performance.
- The renderer smoke test uses `WebViewRenderProcess.terminate()`, the same
  supported simulation as M0. It is not an OS OOM/process-kill proof.
- API 36 is the CI smoke baseline. API 30/33 base64 compatibility is inherited
  from the M0 matrix; M1a does not add a second emulator job.
- Play-updated WebView providers and real public DNS/TLS endpoints remain
  outside this milestone.

## 11. M1b CLI, schema, template, and release scaffolding

### 11.1 One manifest, one validator

`schema/sure-apk.schema.json` is the canonical consumer contract. The CLI
implements the JSON Schema keywords the contract uses (no dependency) plus
cross-field invariants: `minSdk <= targetSdk`, `compileSdk >= targetSdk`,
relative paths without `..`, a PNG/WebP icon, a `specialUse` foreground service
only when the capability is declared, and exclusion of 32-bit ABIs. Failures
carry `E_ANDROID_MANIFEST_INVALID` with JSON-pointer detail. The npm package
ships a byte-identical mirror; `npm run verify` fails on drift.

### 11.2 Single-source versions

`versionSource` points to a JSON file (normally `package.json`). The manifest
declares `versionCodeFormula: "semver-monotonic"`, mapping
`MAJOR.MINOR.PATCH` to `MAJOR*1000000 + MINOR*1000 + PATCH`. `build`,
`version --check`, and `verify --previous` enforce strictly increasing codes
against the previous `latest.json`. Prerelease labels keep the same numeric
code; they are not a second version channel.

### 11.3 Template hydration

`template/` is a neutral Gradle application project. `sure-apk build` renders
`*.tmpl` files, expands `__PACKAGE_PATH__`, copies the consumer `assetsDir` over
the placeholder, copies the pinned wrapper, and writes an app-specific
`res/values/sure_apk_config.xml` (app label, FLAG_SECURE hint, update URL).
The work directory is marked and never silently overwrites a consumer
directory. The template consumes `packages/android-runtime` as a Gradle project.

The root `gradle/verification-metadata.xml` is owned by the runtime/ports
branch. Hydration copies it and adds the pinned `com.android.application`
plugin-marker checksum needed by an application build; the canonical file is not
edited here.

### 11.4 Capability mapping

The base shell requests no permission. Capabilities add only the documented
permission/component blocks (`tcp-tls`/`dns`/`http` network access,
`foreground-service` with `specialUse`, `updater` with `FileProvider`).
`keystore` and `sqlite` add no Android permission. Permissions are deduplicated.
The `flagSecure` value is a consumer hint resource, not a silent runtime policy.

### 11.5 Signing

Keystore material and passwords come from environment variables or stdin JSON.
A base64 keystore is decoded to a mode-`0600` temp file and removed afterwards.
`apksigner` receives environment-variable *names*, not values, in argv. The CLI
rejects password flags on argv. It enables v2 and v3 signing; `apksigner 36`
emits v3 for the `minSdk 29` fixture, and verification accepts either scheme.
`latest.json` records SHA-256, size, versionCode, versionName, minSdk, targetSdk,
ABI, and signer SHA-256.

### 11.6 Shared release-manifest compatibility

The Android fragment keeps the `@shing.wong/sure-wasm-helper` shape
(`version`, `released`, `assets`) and adds fields under the `android-apk` key.
Desktop installers select an exact platform key, so the Android entry is inert.
The adapter is intentionally first-party (zero runtime dependency) and mirrors
the shared shape rather than importing an unpublished package.

### 11.7 Release remains blocked

`.github/workflows/release.yml` is tag-only, uses the protected `release`
environment, references secrets by name only, and refuses to run unless the
owner enables it. It does not publish npm, create a tag, or embed a keystore.
The release gate remains open on physical-arm64 performance evidence and owner
signing secrets.

### 11.8 Verification actually exercised

`npm test`, `npm run lint`, `npm run verify`, and the structural security gate
pass. A neutral fixture outside the repository was built end-to-end with the
real Gradle wrapper and Android SDK: `sure-apk build` produced an unsigned APK,
`sign` signed it with a throwaway `/tmp` keystore (never committed), and
`verify` checked the v3 signature, SHA-256, versionCode, minSdk, ABI, and
`latest.json`. This is fixture evidence, not a published release.
