<!-- SPDX-License-Identifier: MIT -->
# Phase 0 Android Spike — M0 Evidence

> **Status:** Final M0 evidence, merged to `main` on 2026-12-06. The harness
> lives on the throwaway `spike/android-m0` branch and is disposable evidence,
> not the shipped runtime. The compact support contract is
> [`compatibility.md`](compatibility.md).

- **Date:** 2026-12-06
- **Plan:** `BUILD-PLAN.md` §M0
- **Machine summary:** `spike/evidence/SUMMARY.json`
- **Harness:** `spike/README.md`

## 1. Environment and pinned versions

| Component | Version / value |
| --- | --- |
| JDK | OpenJDK 17 update 21 (build 1) |
| Node | 22.23.5 |
| Gradle (wrapper) | 8.11.1 (`sha256 f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6`) |
| Android Gradle Plugin | 8.10.1 |
| Kotlin | 2.1.21 |
| compileSdk / targetSdk | 36 |
| minSdk (spike harness) | 26 |
| minSdk (support floor decided by M0) | **29** |
| Build-tools | 36.0.0 |
| Platform-tools | 37.0.1 |
| Emulator | 37.2.12 |
| `androidx.webkit` | 1.14.0 |
| `androidx.sqlite:sqlite-bundled` | 2.6.1 |
| Bundled SQLite (`sqlite_version()`) | 3.50.1 |
| `dnsjava` (instrumentation test only) | 3.6.3 (BSD-2-Clause) |
| Physical arm64 device | **none attached** |

SDK pieces installed non-interactively with `sdkmanager --licenses` accepted:
`platforms;android-36`, `build-tools;36.0.0`, plus the pre-existing
`platform-tools` and emulator.

Emulators used (all x86_64 `google_apis`): `sure-mail` (API 36), `m0-api33`,
`m0-api30`, `m0-api26`.

## 2. Result summary

| # | Experiment | Status | Scope actually run |
| --- | --- | --- | --- |
| 1 | WebView feature matrix | **PASS_WITH_FINDINGS** | API 26, 30, 33, 36 stock images |
| 2 | SQLite v6 conformance (functional) | **PASS** | API 36 full surface; fresh v6 also API 26/30/33; migration API 30/36; 10k perf **OPEN** |
| 3 | TLS / STARTTLS / DNS / HTTP | **PASS** | API 36 emulator + neutral local servers |
| 4 | Bridge 20 MiB binary + base64 | **PASS** | API 36 both modes; base64 also API 30/33; p95 **OPEN** |
| 5 | IME / rotation / renderer death / 16 KB | **PASS** | API 36 emulator + signed release APKs |
| 6 | Signed APK build/install/upgrade/rollback | **PASS_HEADLESS_ONLY** | `adb`/`pm` checks; PackageInstaller UI **MANUAL** |

**Overall:** **GO (conditional)** for M1a with the locked fallbacks in §9.
Performance and the API 26 floor are **not** GO.

## 3. Exp 1 — WebView feature matrix

Commands (one per API; same test, different AVD):

```bash
adb shell am instrument -w -r \
  -e class com.shingwong.sure.spike.m0.FeatureProbeTest \
  com.shingwong.sure.spike.m0.debug.test/androidx.test.runner.AndroidJUnitRunner
```

| API | WebView provider | `WEB_MESSAGE_LISTENER` | `WEB_MESSAGE_ARRAY_BUFFER` | DOM storage | Module workers | OPFS | SharedArrayBuffer / `crossOriginIsolated` | SAH pool |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 26 | `com.android.chrome` 69.0.3497.100 | **no** | **no** | yes | **no** | **no** | **no / no** | **no** |
| 30 | `com.google.android.webview` 83.0.4103.106 | yes | **no** | yes | yes | **no** | **no / no** | **no** |
| 33 | `com.google.android.webview` 109.0.5414.123 | yes | **no** | yes | yes | yes | **no / no** | **no** |
| 36 | `com.google.android.webview` 133.0.6943.137 | yes | yes | yes | yes | yes | **no / no** | **no** |

Key findings:

1. **Android WebView does not enable cross-origin isolation.** The document
   receives `Cross-Origin-Opener-Policy: same-origin` and
   `Cross-Origin-Embedder-Policy: require-corp` (verified by a same-origin
   `fetch`), but `crossOriginIsolated` stays `false` and `SharedArrayBuffer` is
   undefined on every provider tested. This is a WebView/Chromium limitation,
   not a header bug. A Worker therefore cannot obtain a SAB/SAH pool.
2. **`WEB_MESSAGE_ARRAY_BUFFER` is newer than `WEB_MESSAGE_LISTENER`.** The API
   30 (WebView 83) and API 33 (WebView 109) images support the listener but not
   binary messages. The bridge must auto-negotiate base64 on those providers.
3. **API 26 is not viable on its stock WebView.** The image ships Chrome 69,
   which also lacks module workers and OPFS. This is stronger than the plan's
   "raise `minSdk` to 29" trigger: the failure is provider-version-driven, so
   the runtime needs both a tested WebView floor and an
   `E_ANDROID_WEBVIEW_UNSUPPORTED` screen, or `minSdk 29`.
4. OPFS basic file round-trip works on WebView 133 (API 36) and 109 (API 33),
   but **OPFS + `sqlite3.wasm` is still NO-GO** because the synchronous VFS
   needs `SharedArrayBuffer`, which is unavailable.
5. `Atomics` exists on API 33/36 without SAB; it does not imply cross-origin
   isolation.

**Proposed M1a support floor** (derived only from what was run):

| Capability | Oldest provider observed working | Gate |
| --- | --- | --- |
| `WEB_MESSAGE_LISTENER` + base64 bridge | WebView 83 (API 30) | Provider `< 83` or listener unsupported → `E_ANDROID_WEBVIEW_UNSUPPORTED` |
| `WEB_MESSAGE_ARRAY_BUFFER` binary bridge | WebView 133 (API 36) | Otherwise negotiate base64; never assume binary |
| OPFS basic storage | WebView 109 (API 33) | Optional; not required by the storage port |
| SharedArrayBuffer / SAH pool | **none tested** | Do not depend on it anywhere |

Because the API 26 stock provider is Chrome 69, the concrete recommendation is
**`minSdk 29` plus a runtime WebView-version/listener gate**, not `minSdk 26`.
The gate is the load-bearing part: `minSdk 29` alone does not guarantee a
Play-updated provider. This is a proposed fallback for M1a, not a change made
on this branch.

Evidence:

- `spike/evidence/api26/exp1-webview-api26.json`
- `spike/evidence/api30/exp1-webview-api30.json`
- `spike/evidence/api33/exp1-webview-api33.json`
- `spike/evidence/api36/exp1-webview-api36.json`
- `spike/evidence/commands/exp1-feature-api{26,30,33,36}.log`

## 4. Exp 2 — SQLite v6 conformance (functional)

The spike applies the real `sure-mail` v6 DDL (22 statements), a v5 seed, and
the v5→v6 migration swap (52 statements) with `androidx.sqlite:sqlite-bundled`
3.50.1. Only synthetic neutral rows are used.

Verified on API 36:

- v6 schema stamp `user_version = 6`; all seven tables/columns present;
  `messages.account_id` exists and the legacy `folder` column is gone.
- `RETURNING id` returns a row; `changes()` = 1; `last_insert_rowid()` works.
- JSON1 `json_valid` / `json_extract` (including `$.a.b` and headers).
- `pragma_table_info` and an empty `pragma_foreign_key_check` result set.
- External-content FTS5 + `messages_fts_ai/_ad/_au` triggers: search, update,
  delete and orphan-trigger cleanup all observed.
- Multi-statement batched DDL/writes execute through the port's splitter
  (trigger bodies and quoted semicolons are covered by JVM unit tests).
- v5→v6 migration: 3 messages, 3 locations, 3 threads, 1 draft, 1 sent message;
  RFC-id and content-hash identities resolved; `in_reply_to` extracted from
  JSON headers; FTS `rebuild` works; FK check empty; no `_v5_*`/`_v6_*` tables
  left.
- Persistence: write committed, the host ran
  `adb shell am force-stop com.shingwong.sure.spike.m0.debug`, and a second
  instrumentation run read the nonce `m0-persist-42` back.

Fresh-v6 DDL also passed on API 26, 30 and 33 (bundled SQLite is API-level
independent here). Migration was additionally run on API 30.

**Not run / OPEN:** the 10k-message query/FTS workload, throughput and latency.
The build plan forbids judging performance on the emulator; it requires a
physical arm64 device. No emulator performance number is claimed.

Evidence:

- `spike/evidence/api36/exp2-sqlite-fresh-v6.json`
- `spike/evidence/api36/exp2-sqlite-migration.json`
- `spike/evidence/api36/exp2-persistence-write.json`
- `spike/evidence/api36/exp2-persistence-read.json`
- `spike/evidence/commands/exp2-*.log`

## 5. Exp 3 — TLS / STARTTLS / DNS / HTTP

Neutral local servers listen on all interfaces: `9443` (HTTPS), `9444` (implicit TLS
echo), `9587` (STARTTLS) and `15353/udp` (DNS), reached from the emulator
through the standard Android emulator host alias. The CA and server key are
generated at runtime by
`tools/gen_test_certs.sh` into a temp dir and never committed. The CA is passed
to instrumentation as `-e ca_pem_b64`, not as a file in the repo.

Verified:

- Implicit TLS 1.3 with SNI `example.com` and HTTPS endpoint identification.
- STARTTLS: greeting, EHLO, `220 Ready to start TLS`, upgrade on the same
  socket, post-handshake banner `WELCOME` and echo `TLS-ECHO:PING` preserved.
  The client reads the reply line byte-by-byte, so no plaintext is over-read.
- Fail-closed: an untrusted self-signed CA is rejected
  (`Trust anchor ... not found`); a trusted CA with hostname
  `wrong.example.com` is rejected (`No subjectAltNames ... match`).
- Bounded HTTPS fetch: server advertises 1 MiB, client stops at exactly 65,536
  bytes, status 200.
- DNS: platform `InetAddress` resolves A/AAAA only; MX (`10 mail.example.com.`)
  and SRV (`0 5 587 smtp.example.com.`) resolve through dnsjava against the
  neutral local DNS server. Android has no platform MX/SRV API, so the port
  must carry a BSD-licensed resolver (dnsjava is a candidate).

**Not run:** production/public MX/SRV discovery against real DNS. No real hosts
or credentials were used.

Evidence: `spike/evidence/api36/exp3-tls.json`,
`spike/evidence/commands/exp3-tls-api36.log`,
`spike/evidence/commands/exp3-tls-server-api36.log`.

## 6. Exp 4 — Bridge 20 MiB (functional)

Protocol: page→native chunks under a 256 KiB credit window (64 KiB chunks, max
4 in flight); native verifies sequence, length and byte-for-byte content
against a deterministic xorshift source, ACKs each chunk, and compares SHA-256
with the page's digest.

| Mode | Bytes | Chunks | SHA-256 match | Peak Java heap | Emulator elapsed |
| --- | --- | --- | --- | --- | --- |
| binary (`ArrayBuffer`) | 20,971,520 | 320 | yes | 51,917,808 B | 1.59 s |
| base64 fallback | 20,971,520 | 320 | yes | 70,520,768 B | 2.69 s |

No drops, reordering or content mismatches; heap stayed bounded. Base64 also
delivered 20 MiB on API 30 (WebView 83) and API 33 (WebView 109), where binary
messages are unsupported. Binary on API 26/30/33 is **BLOCKED** by the missing
`WEB_MESSAGE_ARRAY_BUFFER`.

**Not claimed:** p95 ≤ 50 ms. The measured 1.4–1.7 s ACK gaps are emulator
scheduling artifacts and must be re-measured on a physical arm64 device.

Evidence: `spike/evidence/api36/exp4-bridge-20mib-{binary,base64}.json`,
`spike/evidence/api30|api33/exp4-bridge-20mib-base64.json`,
`spike/evidence/commands/exp4-bridge-*.log`.

## 7. Exp 5 — IME, rotation, renderer death, 16 KB

- **IME:** `WindowInsetsCompat` reported an 820 px IME inset on the API 36
  emulator. The WebView itself does not shrink `visualViewport` for the IME;
  when the shell applies the IME inset as bottom padding, `visualViewport.height`
  drops from 837 to 525 CSS px and recovers to 837 after the keyboard hides.
  The shipped shell must own this inset/translation.
- **Rotation:** with `configChanges` handled, landscape → portrait preserved
  `sessionStorage` marker `rotation-marker-77`, the input value and the same
  WebView. Landscape viewport was 915×97 CSS px with the IME still visible.
- **Renderer death:** `adb shell kill` cannot signal the isolated renderer
  (`Operation not permitted`, recorded). The supported
  `WebViewRenderProcess.terminate()` simulation fired
  `onRenderProcessGone`, the activity stayed alive and recreated the WebView
  (`RECOVERED 1`). This is a simulated renderer death, not an OS OOM kill.
- **16 KB pages:** all bundled `.so` files (only `libsqliteJni.so` per ABI)
  have `LOAD` alignment `0x4000`; `zipalign -c -P 16 -v 4` passes for the
  arm64-v8a, x86_64 and universal release APKs.

Evidence: `spike/evidence/api36/exp5-ime-rotation.json`,
`spike/evidence/api36/exp5-renderer-death.json`,
`spike/evidence/commands/exp5-16kb-release.log`.

## 8. Exp 6 — Signed APK build, install, upgrade, rollback

Two throwaway PKCS#12 keystores were generated under a temp directory. Passwords
were passed to `keytool`/Gradle through environment variables and never
committed. Version 1 and 2 use signer A; version 3 uses signer B.

| Artifact | Size | SHA-256 | Signer |
| --- | --- | --- | --- |
| v2 `arm64-v8a` | 3,204,458 B (3.06 MiB) | `04e0acf1…3505aa` | A |
| v2 `x86_64` | 3,114,519 B (2.97 MiB) | `c5da91f5…0060658` | A |
| v2 universal | 4,441,698 B (4.24 MiB) | `5b56696c…873625` | A |

`apksigner verify --verbose` reports APK Signature Scheme v2 = true for every
artifact (v1 JAR signing is false because `minSdk 26` selects v2; that is not a
failure). Certificate SHA-256 A:
`22b43184bbe39e7d1798799f79f6c406ad8f2130fc2851d78d95192499a0d783`;
B: `858cfea89447239273380e32b939e758efc67df25e05e556cc409c4cf4b62ed5`.

Headless checks on API 36:

1. Install v1 (`versionCode 1`) signed by A; launch; marker records
   `first_seen_version=0.0.1`.
2. `adb install -r` v2 (`versionCode 2`, same signer A): success. Relaunch;
   marker shows `first_seen_version=0.0.2` and `previous=...0.0.1...` — app data
   survived the in-place upgrade.
3. Install v3 signed by B: rejected with
   `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
4. Install v1 over v2: rejected with `INSTALL_FAILED_VERSION_DOWNGRADE`.
5. Installed version remains `versionCode=2`, `versionName=0.0.2`.

**Manual gap:** this exercised PackageManager’s headless path, not the
user-confirmed `PackageInstaller` UI. Still to verify manually: the in-app
“update available” prompt, the unknown-sources/install-consent screen, the
same-signer/hash/version gate before launching the session, and post-update
Keystore/DB unlock. No `REQUEST_INSTALL_PACKAGES` permission was added in M0.

Budget: 3.06 MiB arm64 vs the **≤ 15 MiB** clean-shell budget.

Evidence: `spike/evidence/commands/exp6-install-upgrade-api36.log`,
`spike/evidence/commands/exp6-apksigner.log`,
`spike/evidence/exp6-upgrade-marker-v1.txt`,
`spike/evidence/exp6-upgrade-marker-v2.txt`.

## 9. GO / NO-GO and locked fallbacks

**GO (conditional)** for M1a on the strength of the functional API 36 evidence
and the API 30/33 compatibility rows. API 26 is NO-GO (see item 3). The
following are locked now:

1. **`androidx.sqlite:sqlite-bundled` is the storage backend.** WebView OPFS +
   `sqlite3.wasm` is **NO-GO**: Android WebView does not enable
   cross-origin isolation, so `SharedArrayBuffer`/SAH pool are unavailable.
2. **Base64 fallback is mandatory.** `WEB_MESSAGE_ARRAY_BUFFER` was absent on
   WebView 83 (API 30) and 109 (API 33). `bridge-js` must negotiate and fall
   back transparently.
3. **API 26 is NO-GO on its stock WebView.** Chrome 69 lacks
   `WEB_MESSAGE_LISTENER`, module workers and OPFS. The documented fallback is
   applied in `BUILD-PLAN.md`: `minSdk` is raised to 29, and the runtime
   WebView version/listener gate with `E_ANDROID_WEBVIEW_UNSUPPORTED` remains
   mandatory in M1a. The support matrix is recorded in
   [`compatibility.md`](compatibility.md).
4. **No performance claim from the emulator.** The 10k workload and p95 bridge
   latency stay OPEN until a physical arm64 device runs them.

## 10. OPEN, BLOCKED and manual list

| Item | Status | Reason |
| --- | --- | --- |
| 10k-message SQLite query/FTS throughput and latency | **OPEN / BLOCKED** | No physical arm64 device; plan forbids emulator perf claims |
| Bridge p95 ≤ 50 ms chunk latency | **OPEN / BLOCKED** | Same |
| OPFS-vs-bundled SQLite 10k comparative workload | **OPEN** | Depends on physical-device run |
| PackageInstaller user-confirmed update/rollback UI | **MANUAL** | Headless `adb`/`pm` checks only |
| API 26 real-device WebView (Play-updated provider) | **BLOCKED** | Stock image ships Chrome 69; no updated provider tested |
| Real public MX/SRV discovery | **OPEN** | Only neutral local DNS server tested |
| API 26 binary bridge | **BLOCKED** | No `WEB_MESSAGE_ARRAY_BUFFER` on stock provider |
| Renderer death from an OS/OOM kill | **NOT RUN** | `adb shell` cannot signal the isolated renderer; `terminate()` was used |

## 11. Reproduction and public-safety notes

Every PASS above links to a saved JSON or command log under
`spike/evidence/`. The report does not infer a pass for an API/feature that was
not run.

- Test certificates and keystores are generated under temp dirs and are **not**
  in this repository; `.gitignore` excludes `*.jks`, `*.pem`, `*.key` and
  build outputs.
- Evidence contains only `example.com`, the Android emulator host alias,
  loopback, synthetic mail rows and throwaway certificate fingerprints.
- No `package.json`, no M1 code, no product logic and no changes to `main` are
  part of this spike branch.
