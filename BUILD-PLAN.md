<!-- SPDX-License-Identifier: MIT -->
# Build Plan: `sure-android-helper` (Revision 3 — M0 Applied)

**Status:** Revised build plan (all P0/P1 findings from `BUILD-PLAN-REVIEW.md` resolved; M0 functional evidence committed; the documented M0 fallbacks are applied — bundled SQLite locked, `minSdk 29`, base64 negotiation mandatory). Physical-arm64 performance and the user-confirmed updater UI remain `OPEN`.
**Repository:** `https://github.com/ShingWong/sure-android-helper` (`@shing.wong/sure-android-helper`)
**Target Consumers:** `sure-mail` (M2, first consumer), `sure-agent-term` (M3, second consumer)
**License:** MIT (permissive dependencies only: MIT / Apache-2.0 / BSD / ISC; zero GPL, zero Google Play Services / GMS / Firebase)

---

## 0. Locked Owner Decisions (Resolving `BUILD-PLAN-REVIEW.md` §Open Decisions)

| Decision | Locked Choice |
| --- | --- |
| **Governance / Spec delta** | **Explicit new program** authorizing a generic Android host runtime (zero product logic). Stage 0 records the decision and spec delta in the owning product repositories and the hub before M0 begins. |
| **Storage backend** | **Locked by M0 (2026-12-06): bundled modern SQLite** (`androidx.sqlite:sqlite-bundled`, Apache-2.0, SQLite 3.50.1). WebView OPFS + `sqlite3.wasm` is **NO-GO**: Android WebView does not enable cross-origin isolation, so `SharedArrayBuffer`/SAH pool are unavailable on the tested API 26/30/33/36 stock providers. Android API-26 framework SQLite remains **explicitly rejected**. |
| **At-rest security model** | **Android FBE + app sandbox + `allowBackup="false"` + `dataExtractionRules` + `KeystorePort`-encrypted credentials/secrets** (encrypts consumer account credentials and wraps vault/SSH key material). Full SQLCipher DB encryption is **not** required for v0.1/v0.3. |
| **SDK & ABI targets** | **`minSdk = 29`** (M0 applied the documented fallback: API 26 stock WebView 69 lacks `WEB_MESSAGE_LISTENER`, module workers and OPFS; the runtime WebView-floor gate remains mandatory), **`compileSdk = 36`**, **`targetSdk = 36`**. **`abiFilters = ["arm64-v8a", "x86_64"]`** (`arm64-v8a` for release APKs; `x86_64` for emulator/dev; 32-bit `armeabi-v7a` explicitly excluded; 16 KB page alignment verified for all bundled `.so` files). |
| **APK update UX** | **User-confirmed updates** via Android `PackageInstaller` + `REQUEST_INSTALL_PACKAGES` + `FileProvider` + immutable `PendingIntent` + same-signer check + monotonic `versionCode` + SHA-256 verification. Silent updates are explicitly out of scope. |
| **M3 SSH2 engine** | **Pure-JVM SSH2 first** (`sshj` or Apache MINA SSHD, Apache-2.0) to avoid NDK, ABI, and 16 KB page-size risk unless benchmarks justify Rust `russh` (`cargo-ndk`, `-Wl,-z,max-page-size=16384`). **No GPL BusyBox.** |

---

## 1. Charter & Non-Negotiable Rules

`sure-android-helper` is the Android packaging and generic platform-host twin of
`@shing.wong/sure-wasm-helper`. It packages Project Sure web/WASM apps into
**standalone, sideloadable Android APKs** that run directly on Android with:

- **Zero VPN tunnel** (no Tailscale, WireGuard, SSH tunnel, or `adb reverse`)
- **Zero remote host service unit** (no desktop/server daemon)
- **Zero Termux dependency**
- **Zero product logic in the helper** — `sure-android-helper` knows nothing about
  email, IMAP, SMTP, threads, drafts, terminals, xterm, PTYs, or SSH. Product
  adapters (`packages/host-android`) and product-specific native plugins live
  strictly in `sure-mail` and `sure-agent-term`.

### Non-Negotiable Rules

1. **Permissive licenses only + SPDX headers** on every first-party file
   (Kotlin, TypeScript, Gradle, XML, shell, test, Markdown). Every third-party
   dependency must be MIT / Apache-2.0 / BSD / ISC — enforced by a CI third-party
   license scan and generated `NOTICE` (`docs/licenses.md`). Zero GPL/LGPL/AGPL
   (no BusyBox!). Zero GMS / Firebase / telemetry.
2. **Fail-closed WebView hardening:**
   - Serve bundled assets exclusively via AndroidX `WebViewAssetLoader` on
     `https://appassets.androidplatform.net/` — **never** `file://`.
   - `javaScriptEnabled = true`, **`domStorageEnabled = true`** (required for
     `sessionStorage` tab persistence), `allowFileAccess = false`,
     `allowContentAccess = false`, `allowUniversalAccessFromFileURLs = false`,
     `mixedContentMode = MIXED_CONTENT_NEVER_ALLOW`, `WebView.setWebContentsDebuggingEnabled(false)` in release builds.
   - Strict CSP injected via response headers (`default-src 'self' 'wasm-unsafe-eval'`; no remote script/eval).
   - `onReceivedSslError` **always cancels** (never bypass TLS validation).
   - Strict `shouldOverrideUrlLoading` allowlist: only `https://appassets.androidplatform.net/*`
     loads in the WebView; external `http(s)://` links open in the system browser
     / Custom Tabs; `javascript:`, `file:`, `content:`, `intent:` schemes are rejected.
   - Deny geolocation, camera, microphone, and file-chooser requests by default
     (opt-in only if a future capability explicitly declares and prompts for them).
   - Handle `onRenderProcessGone` deterministically (tear down dead WebView,
     recover cleanly or present an explicit reload banner without crashing the app).
   - Register bridge strictly via `WebViewCompat.addWebMessageListener` scoped to
     `setOf("https://appassets.androidplatform.net")` AND verify `sourceOrigin`
     on every incoming message; never expose unscoped `@JavascriptInterface`.
   - Runtime WebView feature-floor check (`WebViewFeature.WEB_MESSAGE_LISTENER`):
     if the device's WebView provider is too old, fail closed with an explicit
     unsupported-WebView screen (`E_ANDROID_WEBVIEW_UNSUPPORTED`) instead of
     partially booting.
3. **Least-privilege capabilities & explicit permission matrix** (§4).
4. **No secrets in argv, logs, crash dumps, or backups:** `allowBackup="false"`,
   explicit `dataExtractionRules` + `fullBackupContent` excluding app databases
   and Keystore metadata, `FLAG_SECURE` policy for sensitive screens, zero
   passwords on CLI argv (env/stdin only).
5. **No unverified claims:** Every runtime assumption is gated by the M0 matrix
   and committed evidence on `main`.

---

## 2. Clean Boundary: Helper vs. Product Apps

| Concern | `sure-android-helper` (Generic, MIT) | Product APKs (`sure-mail`, `sure-agent-term`) |
| --- | --- | --- |
| **WebView shell** | Hardened `SureWebViewActivity`, `WebViewAssetLoader`, CSP headers, `onRenderProcessGone`, external-link allowlist, back-button routing, IME `WindowInsetsCompat` & rotation handling, unsupported-WebView gate | Supplies built web/WASM assets, icon, theme, and `sure-apk.json` |
| **JS ↔ Native bridge** | Origin-pinned `WebMessageListener` + negotiated binary (`WEB_MESSAGE_ARRAY_BUFFER`) / base64 fallback, credit-window backpressure, max-frame enforcement, close/cancel semantics | Registers product handlers only |
| **Generic native ports** | `KeystorePort` (AES-256-GCM hardware-backed secret store), `TcpTlsPort` (`SSLSocket` + SNI + `HTTPS` endpoint ID + `STARTTLS` + cleartext enforcement), `DnsPort` (SRV/MX/TXT/A/AAAA lookup), `HttpPort` (bounded HTTPS fetch), `SqlitePort` (bundled `androidx.sqlite:sqlite-bundled` if selected by M0), `ForegroundKeeper` (`specialUse` FGS), `ApkUpdater` (`PackageInstaller` + `FileProvider` + same-signer + SHA-256), `PluginRegistry` | **`sure-mail` (`packages/host-android`):** `AndroidNetPorts` (refactored `NetPorts` interface), `AndroidStoreClient` (`store.exec`), `AndroidDnsPort`, `AndroidHttpPort`, `AndroidKeystore` (encrypting account credentials).<br>**`sure-agent-term` (`packages/host-android-plugin`):** product-local plugin via `PluginRegistry` for pure-JVM SSH2 (with known-hosts/TOFU), optional local PTY (gated on separate JNI `forkpty` spike), and native extra-key bar (`Esc`/`Tab`/`Ctrl`/`Alt`/arrows) |
| **Build, Signing & Release CLI** | `sure-apk` CLI (`init`, `build`, `sign`, `manifest`, `merge-manifest`, `verify`), `sure-apk.schema.json`, Gradle template, pinned toolchain & dependency verification, license scan, reuses `@shing.wong/sure-wasm-helper/manifest` | Calls `sure-apk` in its Release workflow |

---

## 3. Target Repository Layout (`v0.1.0`)

```text
sure-android-helper/
  BUILD-PLAN.md                  # This build plan
  README.md                      # Charter, quick start, gates
  LICENSE                        # MIT
  AGENTS.md                      # Repo rules & boundaries
  package.json                   # Root workspace (@shing.wong/sure-android-helper)
  schema/
    sure-apk.schema.json         # Canonical consumer manifest schema (+ --check)
  packages/
    bridge-js/                   # Zero-dep TypeScript WebView client SDK
      src/
        index.ts                 # SureAndroidBridge (feature detect, binary/base64, RPC)
        tcp.ts                   # Generic TCP/TLS + STARTTLS stream client
        dns.ts                   # Generic DNS lookup client (MX, SRV, TXT, A, AAAA)
        http.ts                  # Generic bounded HTTPS fetch client
        keystore.ts              # Generic Keystore secret store client
        sqlite.ts                # Generic SQLite exec/transaction client (per M0)
        lifecycle.ts             # Foreground keeper, back nav, IME insets, updater
      test/                      # node --test against mock WebMessagePort (binary + base64)
    android-runtime/             # Reusable Kotlin Android library (minSdk 29, compile/target 36)
      build.gradle.kts           # Shipped inside npm tarball (avoids Maven Central publish;
                                 # AndroidX/Google Maven deps pinned via Gradle verification)
      src/main/
        AndroidManifest.xml
        res/xml/network_security_config.xml
        res/xml/data_extraction_rules.xml
        res/xml/backup_rules.xml
        res/xml/file_paths.xml   # FileProvider paths for ApkUpdater
        kotlin/com/shingwong/sure/android/
          SureWebViewActivity.kt # Hardened WebView, asset loader, CSP, insets, recovery
          WebViewSupport.kt      # Feature-floor check + E_ANDROID_WEBVIEW_UNSUPPORTED UI
          BridgeRouter.kt        # Origin-checked listener, binary/base64 framing, credits
          KeystorePort.kt        # Android Keystore AES-256-GCM secret store
          TcpTlsPort.kt          # SSLSocket + SNI + HTTPS hostname verify + STARTTLS
          DnsPort.kt             # Generic DNS resolver (MX, SRV, TXT, A, AAAA)
          HttpPort.kt            # Bounded HTTPS client (timeouts, size caps, TLS fail-closed)
          SqlitePort.kt          # Bundled modern SQLite + FTS5 + RETURNING (per M0)
          ForegroundKeeper.kt    # specialUse Foreground Service + notification channel
          ApkUpdater.kt          # latest.json + SHA-256 + signer + versionCode + PackageInstaller
          PluginRegistry.kt      # Typed extension hook for consumer-owned native modules
      src/test/                  # JVM unit tests (framing, credits, origin, TLS, manifest, SHA-256)
      src/androidTest/           # Instrumented emulator tests (WebView, ports, lifecycle)
    cli/                         # `sure-apk` CLI (reuses @shing.wong/sure-wasm-helper/manifest)
      src/
        index.ts                 # init, build, sign (env/stdin only), manifest, merge-manifest, verify
        schema.ts                # Generated/checked validator from schema/sure-apk.schema.json
        version.ts               # Single-source versionName & monotonic versionCode derivation
        template.ts              # Hydrates consumer Gradle project + manifest permissions
        manifest.ts              # Thin adapter over @shing.wong/sure-wasm-helper/manifest
      test/                      # node --test CLI, schema, version, manifest, merge tests
  template/                      # Minimal Gradle wrapper app template + dependency verification
  scripts/
    verify.mjs                   # Orchestrates JS, CLI, Gradle JVM, schema/license/docs checks
  docs/
    index.md
    design.md                    # ADRs (governance/spec alignment, origin, bridge, SQLite, TLS, signing)
    threat-model.md              # At-rest FBE/Keystore model, backup/screenshot/log/logout rules
    bridge-protocol.md           # Wire contract, binary/base64 negotiation, credits, RPCs
    compatibility.md             # SDK/ABI/WebView provider matrix & 16 KB page alignment
    licenses.md                  # Permissive policy + generated third-party NOTICE process
    errors.md                    # Stable E_ANDROID_* error codes
    phase0-android-spike.md      # Committed M0 matrix measurements & GO/NO-GO decision
```

**Distribution note (honest wording):** Shipping `packages/android-runtime` source
inside the `@shing.wong/sure-android-helper` npm tarball avoids *publishing* to
Maven Central (one npm release channel). Consumer Gradle builds still resolve
pinned AndroidX/Kotlin artifacts from Google Maven / Maven Central using Gradle
dependency verification (`gradle/verification-metadata.xml`), with a documented
offline-cache build path.

---

## 4. Consumer Manifest (`sure-apk.json`) & Permission Matrix

Validated by `schema/sure-apk.schema.json` (`sure-apk verify --check`):

```json
{
  "appName": "Sure Mail",
  "appId": "com.shingwong.suremail",
  "versionSource": "package.json",
  "versionCodeFormula": "semver-monotonic",
  "assetsDir": "packages/ui/dist-web",
  "requiredAssets": ["index.html", "core.wasm", "store-worker.js"],
  "icon": "assets/icon.png",
  "minSdk": 29,
  "compileSdk": 36,
  "targetSdk": 36,
  "abiFilters": ["arm64-v8a", "x86_64"],
  "capabilities": ["keystore", "tcp-tls", "dns", "http", "sqlite", "updater"],
  "fgsType": null,
  "flagSecure": "sensitive",
  "updateUrl": "https://github.com/ShingWong/sure-mail/releases/latest/download/latest.json",
  "plugins": []
}
```

### Capability → Android Permission / Component / Runtime-Prompt Matrix

| Capability | Android Permissions | Manifest Components | Runtime Prompt / Behavior |
| --- | --- | --- | --- |
| *(base shell)* | *(none)* | `SureWebViewActivity`, `network_security_config.xml`, `allowBackup="false"`, `dataExtractionRules`, `fullBackupContent` | None; fail-closed if WebView lacks `WEB_MESSAGE_LISTENER` |
| `keystore` | *(none)* | *(none)* | None; AES-256-GCM key in Android Keystore (invalidated/re-keyed policy in `docs/threat-model.md`) |
| `sqlite` | *(none)* | Bundled `androidx.sqlite:sqlite-bundled` (if M0 chooses native) | None; DB stored in private app sandbox (`noBackupFilesDir` or `databases/` excluded from backup) |
| `tcp-tls` | `INTERNET`, `ACCESS_NETWORK_STATE` | *(none)* | None; port enforces TLS-only (cleartext allowed ONLY for explicit `STARTTLS` upgrade on allowlisted ports before handshake; raw cleartext rejected) |
| `dns` | `INTERNET`, `ACCESS_NETWORK_STATE` | *(none)* | None; bounded SRV/MX/TXT/A/AAAA queries with timeout |
| `http` | `INTERNET`, `ACCESS_NETWORK_STATE` | *(none)* | None; HTTPS-only, bounded response bytes & redirect limit, fail-closed TLS |
| `foreground-service` | `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS` (optional API 33+) | `ForegroundKeeperService` with `android:foregroundServiceType="specialUse"` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` | Notification permission prompt on API 33+; note FGS prevents premature idle kill but **cannot** survive OS process death / OOM |
| `updater` | `INTERNET`, `REQUEST_INSTALL_PACKAGES` | `FileProvider` (`file_paths.xml`) | User must grant "Install unknown apps" special access + confirm Android `PackageInstaller` system dialog; verifies SHA-256, monotonic `versionCode`, and same signing certificate before install |

---

## 5. Bridge Wire Contract (`docs/bridge-protocol.md`)

- **Origin check:** `WebViewCompat.addWebMessageListener` scoped to
  `setOf("https://appassets.androidplatform.net")`, plus per-message
  `sourceOrigin` assertion (`E_ANDROID_ORIGIN_DENIED`).
- **Transport negotiation:** At handshake (`bridge:hello`), native reports
  supported capabilities, `webviewVersion`, `maxFrameBytes` (default `64 KiB`),
  and `binarySupported` (`WebViewFeature.isFeatureSupported(WEB_MESSAGE_ARRAY_BUFFER)`).
  - Binary mode sends raw `ArrayBuffer` / `ByteArray` frames for stream data.
  - Fallback mode encodes stream chunks as base64 strings transparently inside
    `bridge-js` so consumers see one identical `Uint8Array` API.
- **RPC envelopes:**
  - Request: `{ id, port, op, params }` (with explicit `cancel` op for in-flight
    connect/DNS/HTTP/SQL operations).
  - Response: `{ id, ok: true, result }` or `{ id, ok: false, code: "E_ANDROID_*", message }`.
- **Ports covered:** `keystore` (`get/set/delete/clear`), `tcp` (`open/startTls/write/credit/close`),
  `dns` (`lookup`), `http` (`fetch`), `sqlite` (`open/exec/batch/close`, per M0),
  `lifecycle` (`fgsStart/fgsStop/setFlagSecure/openExternal`), `updater` (`check/download/install`),
  and `plugin:<name>`.
- **TLS enforcement in `TcpTlsPort.kt`:** Because `network_security_config.xml`
  does not govern raw `SSLSocket`, `TcpTlsPort.kt` explicitly enforces:
  - SNI (`SNIHostName`) + `sslParameters.endpointIdentificationAlgorithm = "HTTPS"`.
  - Strict system trust store (custom CA only if explicitly configured; test-only
    self-signed flag compiled out / disabled in release builds).
  - Connect & handshake timeouts + cancellation.
  - Proper buffered-byte preservation across `STARTTLS` upgrade (zero lost
    post-handshake bytes).
- **Credit-window backpressure:** Per-handle `256 KiB` default in-flight credit
  window, `64 KiB` max chunk, reader pauses at `0` credits and resumes on
  `tcp:credit`.
- **Stable error codes (`docs/errors.md`):**
  `E_ANDROID_WEBVIEW_UNSUPPORTED`, `E_ANDROID_ORIGIN_DENIED`,
  `E_ANDROID_CAPABILITY_DISABLED`, `E_ANDROID_BRIDGE_CLOSED`,
  `E_ANDROID_FRAME_TOO_LARGE`, `E_ANDROID_TCP_CONNECT`, `E_ANDROID_TLS_VERIFY`,
  `E_ANDROID_TCP_CLOSED`, `E_ANDROID_DNS_FAILED`, `E_ANDROID_HTTP_FAILED`,
  `E_ANDROID_KEYSTORE`, `E_ANDROID_SQLITE`, `E_ANDROID_UPDATE_HASH`,
  `E_ANDROID_UPDATE_SIGNER`, `E_ANDROID_UPDATE_VERSION`,
  `E_ANDROID_INSTALL_PERMISSION`, `E_ANDROID_PTY_UNAVAILABLE`,
  `E_ANDROID_MANIFEST_INVALID`.

---

## 6. Phased Milestones & Go/No-Go Gates

### Stage 0 — Pre-M0 Governance & Spec Delta (Before Writing Code)

Update the Sure stack contracts so Android work is formally authorized instead of
contradicting existing docs:
1. **Owning product repositories:** Record the decision authorizing a generic
   Android host runtime replacing the relay/local host on mobile while keeping
   product logic out; unblock APK distribution; amend the non-goal wording from
   *"launcher/installer only"* to *"generic platform host runtime / launcher
   only — no product logic per OS"*.
2. **Terminal product:** Record that the standalone Android APK moves into the
   post-M4 Android track (keeping offline PWA deferred to `1.0`).
3. **Hub:** Register `sure-android-helper`, its pinned versions, and its place in
   the system map and project record.

---

### M0 — Phase 0 Android Spike (Evidence Committed to `main` — Hard Gate)

**Status (2026-12-06):** functional evidence committed to
`docs/phase0-android-spike.md`; matrix reference in `docs/compatibility.md`.
Overall **GO (conditional)** for M1a. Physical-arm64 performance and the
user-confirmed `PackageInstaller` UI remain `OPEN`/`MANUAL`.

Run on throwaway branch `spike/android-m0`; **commit the final evidence report
to `docs/phase0-android-spike.md` on `main`** (same discipline as
`sure-agent-term/docs/phase0-spike.md`).

**Measurement rule (honoring `mobile-testing.md`):**
- **Functional & compatibility assertions** run on the existing API 36 emulator
  rig (`scripts/android-emulator.mjs`) plus CI emulator targets (API 26, 30, 33, 36).
- **Throughput, latency, and 10k-message performance numbers** are measured on a
  **physical arm64 Android device** (never judged on the software emulator!).

| # | Matrix Experiment | Pass Criteria |
| --- | --- | --- |
| 1 | **WebView feature matrix** | Probe `WEB_MESSAGE_LISTENER`, `WEB_MESSAGE_ARRAY_BUFFER`, `domStorage`, module workers, OPFS, SAH pool, `COOP`/`COEP`, and `crossOriginIsolated` across API 26/30/33/36 WebView providers; define exact minimum WebView floor + `E_ANDROID_WEBVIEW_UNSUPPORTED` screen. |
| 2 | **SQLite v6 conformance (CRITICAL)** | Run the **actual `sure-mail-model` v6 schema**, a real v5→v6 migration copy, external-content **FTS5** + triggers, **`RETURNING id`**, **JSON1** (`json_valid`/`json_extract`), `pragma_table_info`/`pragma_foreign_key_check`, multi-statement DDL batches, `changes()`/`last_insert_rowid()`, worker-protocol parity, and a **10k-message** query/FTS workload across (a) WebView OPFS vs. (b) **`androidx.sqlite:sqlite-bundled`** over the bridge. Verify persistence across forced process death. |
| 3 | **TLS + STARTTLS + DNS + HTTP** | Verify `TcpTlsPort` (implicit TLS 993 + STARTTLS 587 with buffered-byte check, SNI, `HTTPS` endpoint ID, fail-closed bad cert/hostname), `DnsPort` (SRV/MX lookup), and `HttpPort` (bounded HTTPS fetch). |
| 4 | **Bridge binary & base64 backpressure** | Stream **20 MiB** in **both** binary (`WEB_MESSAGE_ARRAY_BUFFER`) and base64 fallback modes under the `256 KiB` credit window on a physical device; assert zero drops/reordering, bounded heap, and p95 chunk latency `<= 50 ms`. |
| 5 | **IME, rotation, `onRenderProcessGone` & 16 KB pages** | Verify `WindowInsetsCompat` `visualViewport.height` with soft keyboard at `390dp`, screen rotation without losing `sessionStorage` state, clean recovery on simulated renderer death, and 16 KB ELF alignment check on all bundled `.so` libs (`arm64-v8a`). |
| 6 | **Signed APK build, install, upgrade & rollback** | Build signed `arm64-v8a` + `x86_64` APKs on `ubuntu-latest` CI (pinned Gradle/AGP/Kotlin/JDK), verify `apksigner verify --verbose`, test `v1 → v2` user-confirmed in-place upgrade (same signer, preserving DB/Keystore) and verify mismatched-signer / downgrade rejection. Budget: clean shell APK `<= 15 MiB`. |

**Explicit NO-GO Fallbacks (applied by M0, 2026-12-06):**
- WebView OPFS SQLite failed on every tested provider → **locked `androidx.sqlite:sqlite-bundled` (`SqlitePort.kt`)**.
- `WEB_MESSAGE_ARRAY_BUFFER` was missing on WebView 83 (API 30) and 109 (API 33) → **base64 fallback is mandatory** in `bridge-js`.
- API 26 stock WebView 69 could not run `WEB_MESSAGE_LISTENER` or module workers → **`minSdk` raised to 29** with a runtime WebView-floor gate (`E_ANDROID_WEBVIEW_UNSUPPORTED`). The exact matrix is recorded in `docs/compatibility.md`.

---

### M1a — `sure-android-helper` Core Shell, Bridge & Test Harness

Split M1 into two focused milestones so contracts lock cleanly:
1. Initialize `sure-android-helper` (public MIT repo), pinned toolchains
   (Gradle, AGP, Kotlin, JDK 17/21, `compileSdk 36`), Gradle dependency
   verification (`verification-metadata.xml`), and third-party license scan +
   `NOTICE` generation (`docs/licenses.md`).
2. Implement `SureWebViewActivity.kt`, `WebViewSupport.kt` (feature floor +
   `E_ANDROID_WEBVIEW_UNSUPPORTED`), `BridgeRouter.kt` (origin check, binary +
   base64 negotiation, credit backpressure, cancel), and `packages/bridge-js`
   core RPC/stream client.
3. Wire CI (`ci.yml`): Node 22 tests (binary + base64 mock ports), Gradle JVM
   unit tests, **Android emulator instrumented smoke job** (verifying WebView
   origin isolation, CSP, `onRenderProcessGone`, and bridge echo), and pinned
   reusable Security gate (`ci-gate.yml`).

### M1b — Generic Ports, `sure-apk` CLI, Signing, Docs & `v0.1.0` Release

1. Implement generic native ports: `KeystorePort.kt`, `TcpTlsPort.kt`,
   `DnsPort.kt`, `HttpPort.kt`, M0-selected `SqlitePort.kt`,
   `ForegroundKeeper.kt` (`specialUse`), `ApkUpdater.kt` (`PackageInstaller` +
   `FileProvider` + SHA-256 + same-signer + `versionCode`), and `PluginRegistry.kt`.
2. Implement `packages/cli` (`sure-apk`):
   - `schema/sure-apk.schema.json` + generated validator `--check`.
   - Single-source `versionName` / monotonic `versionCode` derivation + `--check`.
   - `sure-apk init/build/sign/verify` (keystore secrets strictly via env/stdin — never argv!).
   - Extend/reuse `@shing.wong/sure-wasm-helper/manifest` with optional Android
     fields (`versionCode`, `abi`, `minSdk`, `signerSha256`) and verify existing
     desktop installers (`install.sh`, `install.ps1`) ignore unknown `android-apk`
     entries cleanly.
3. Complete `docs/{index,design,threat-model,bridge-protocol,compatibility,licenses,errors}.md`.
4. Publish `@shing.wong/sure-android-helper@0.1.0` to npm (with provenance), tag
   `v0.1.0`, and record in the hub.

---

### M2 — First Consumer: `sure-mail` Standalone Android APK (`sure-mail` `v0.3.0`)

1. **Refactor `sure-mail` host boundary:**
   - Extract `NetPorts` interface from `RelayNetPorts` in `packages/host-web`.
   - Add `packages/host-android` in `sure-mail`:
     - `AndroidNetPorts` (`TcpTlsPort` + `DnsPort` + `HttpPort` matching
       `open/upgrade/write/close/lookup/fetch` semantics),
     - `AndroidStoreClient` (implementing `StoreClient` / `store.exec` over the
       M0-selected SQLite backend with parity tests against `node:sqlite`),
     - `AndroidKeystore` encrypting account credentials via `KeystorePort`
       (with explicit migration and logout wipe).
2. **Build & manifest wiring:**
   - Add `sure-apk.json` pointing `assetsDir` at **`packages/ui/dist-web`**
     (produced by full `npm run build`, bundling `index.html`, `core.wasm`,
     `store-worker.js`, and all UI/WASM assets) with single-source versioning.
3. **Android-specific UI & E2E verification:**
   - Dedicated Android emulator/device E2E suite (separate from the 24 desktop
     browser baselines!): IME keyboard insets on Compose tab, edge-to-edge,
     rotation, system font scaling, dark mode, TalkBack labels, external link
     handoff, attachment download safety, account add/sync, FTS5 search,
     thread tabs, draft save/reopen/send, and forced process-death persistence.
4. **Release:** Add signed `sure-mail-arm64.apk` (and `latest.json` entry) to
   `sure-mail`'s tag-only protected Release workflow using a dedicated
   `sure-mail` signing keystore, verifying desktop `install.sh` / `install.ps1`
   remain unaffected.

---

### M3 — Second Consumer: `sure-agent-term` Standalone Android APK

1. **Dedicated M3 pre-flight spike (before M3 implementation):**
   - Measure pure-JVM SSH2 (`sshj` / Apache MINA SSHD) throughput/latency/memory
     against xterm 6 inside Android WebView; only consider Rust `russh` JNI if
     pure-JVM fails measured budgets.
   - If local on-device shell PTY is included, run a dedicated JNI `forkpty` /
     `posix_openpt` + `/system/bin/sh` spike under Android 10–16 SELinux `W^X`
     (strictly **zero GPL BusyBox**). If SELinux blocks reliable local PTY, ship
     M3 honestly as **SSH-only** on Android.
2. **Product-local native plugin (`packages/host-android-plugin` in `sure-agent-term`):**
   - Direct SSH2 client + **mandatory known-hosts / TOFU host-key verification
     UX** (no security regression vs. desktop!).
   - Vault wrapping key / SSH private keys protected via `KeystorePort`.
   - `ForegroundKeeper` (`specialUse`) keeping active SSH sessions alive during
     app switches (explicitly documenting that OS process death still ends
     sessions, with clean reconnect UX).
   - Native extra-key bar (`Esc`, `Tab`, `Ctrl`, `Alt`, `↑↓←→`, `|`, `/`, `-`)
     docked above the IME soft keyboard.
3. **Release:** Add signed `sure-agent-term-arm64.apk` + `latest.json` entry to
   `sure-agent-term`'s tag-only protected Release workflow with a dedicated
   `sure-agent-term` signing keystore.

---

## 7. Signing, Secrets & Supply-Chain Policy

- **Dedicated release `.jks` keystore per product app** (`sure-mail` and
  `sure-agent-term` never share signing keys), backed up offline by the owner.
- **Tag-only protected GitHub Release environment** (`release` environment
  restricted to `v*` tags) holding:
  `ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
  `ANDROID_KEY_PASSWORD`.
- `sure-apk sign` reads secrets strictly from environment variables or stdin
  (never argv), signs with `apksigner` (APK Signature Scheme v2 + v3), runs
  `apksigner verify --verbose`, records SHA-256, byte size, `versionCode`,
  `minSdk`, `abi`, and `signerSha256` into `latest.json`, and `ApkUpdater.kt`
  verifies all four before invoking Android's user-confirmed `PackageInstaller`.
- **Build hygiene:** Pin Gradle, AGP, Kotlin, JDK, `compileSdk 36`, and build
  tools; enforce Gradle `verification-metadata.xml`; run third-party license scan
  + `NOTICE` check in CI.
