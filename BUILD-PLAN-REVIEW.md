<!-- SPDX-License-Identifier: MIT -->
# Review: `sure-android-helper` Build Plan

**Document reviewed:** `BUILD-PLAN.md` (pre-M0 draft)
**Review date:** 2026-12-06
**Scope:** architecture, security, storage, release, CI, and alignment with the current Sure stack
**Method:** document review against the current product and helper trees plus the hub's cross-cutting policies. No build or runtime experiment was run.

---

## Verdict

| Area | Readiness |
|---|---|
| Charter and helper/product boundary | Strong |
| WebView hardening instincts | Strong |
| Bridge/backpressure design | Promising, needs feature-floor proof |
| SQLite strategy | **Underestimated; blocking** |
| Spec/roadmap alignment | **Conflicts with recorded decisions** |
| Product-side adapter design | **Undefined** |
| Security/permissions completeness | **Material gaps** |
| Release/version/manifest mechanics | **Fragile** |
| Test/CI plan | Too thin for the promises |

**Recommendation:** conditional GO after the P0 fixes below. Without them, M0 will measure the wrong things and M1 will lock contracts that cannot be implemented on `minSdk 26`.

---

## What is strong

- The helper/product split is correct: the helper owns the WebView shell, bridge, generic ports, CLI, and release mechanics; products keep IMAP/SMTP/SSH/PTY semantics.
- Fail-closed WebView rules are the right default: asset-loader origin, no `file://`, TLS cancellation, external-link handoff, origin-pinned `WebMessagePort`, no unscoped `@JavascriptInterface`.
- The capability manifest is a good idea; least privilege is enforced at the manifest and runtime.
- Credit-based backpressure with bounded chunks is the right shape for IMAP attachments and SSH floods.
- Per-product signing keys are correct.
- The Phase 0 GO/NO-GO gate is the right discipline and should be preserved.
- The docs set (`bridge-protocol`, `errors`, `phase0`) is the right minimum.

---

## Blocking issues — fix before M0

### 1. The plan silently reverses recorded architecture decisions

This is the biggest governance problem.

- A recorded product decision rejected the hosted-bridge shape, kept the relay out of the credential path, and left a native mobile host as an open option. It did not choose it.
- The product distribution note said Android APK was **blocked**: “there is no local host on a phone.”
- `sure-mail/docs/INVARIANTS.md` has a non-goal: “a native-code-per-platform client. The payload is `core.wasm` plus a host; per-OS code is a launcher/installer only.”
- `sure-agent-term/README.md` says Android APK and offline PWA are deferred to `1.0`.

The plan is a legitimate new architecture: a generic Android host with native sockets/storage replacing the relay/local host. But it must be recorded as a new decision, and the invariants/distribution/roadmap must be updated to say a **generic platform host runtime** is allowed while product logic stays out. Otherwise M2/M3 will be built against a spec that still says “blocked” and “launcher only.”

**Fix:** add a spec/decision delta in the owning product repos and the hub before M0; amend the non-goal wording; update the distribution note, decision record, part index, and project record.

### 2. The SQLite strategy ignores what the v6 store actually requires

The plan treats “Android + SQLite” as one known. It is not. The v6 contract uses:

- external-content **FTS5** with triggers (`packages/core/src/store/fts.generated.ts`);
- **`RETURNING id`** for drafts and sent audit (`packages/core/src/store/queries.ts`);
- **JSON1** (`json_valid`, `json_extract`) in the v5→v6 migration;
- `pragma_table_info` and `pragma_foreign_key_check` result sets;
- multi-statement DDL/transaction batches (`MIGRATE_V6_BEGIN`, `MIGRATE_V6_COMMIT`);
- `changes()` / `last_insert_rowid()` semantics;
- a worker protocol where `RETURNING` must be treated as row-producing (`packages/host-web/src/store/worker-main.ts`).

Android’s **framework** SQLite on API 26 predates `RETURNING` by years and may or may not have FTS5/JSON1 enabled. `SQLiteDatabase.execSQL` does not execute multi-statement DDL the way the browser worker’s `db.exec(sql)` does. The plan’s Phase 0 experiment only says “test FTS5, RETURNING, transactions” — that is not enough to choose the storage backend.

**Fix:** Phase 0 must run the **actual v6 schema**, a real v5→v6 migration copy, draft save/mark-sent, FTS search, and a 10k-message workload on each target API. Decide explicitly between:

- OPFS only if `crossOriginIsolated`, `SharedArrayBuffer`, OPFS, the SAH pool, module workers, and COOP/COEP all work in WebView; or
- a **bundled modern SQLite** (e.g. an NDK/`androidx.sqlite` bundled build), not framework SQLite; or
- a different engine, if the existing storage contract allows it.

Add an on-device conformance test against `sure-mail-model` `STORAGE_SCHEMA`, plus worker-parity tests for multi-statement execution, `RETURNING`, `changes`, `insertId`, and timeouts.

### 3. The product-side host adapter is missing

The plan says “wire `packages/host-web` to `TcpTlsPort`,” but `host-web` is not an interface:

- `MailHost.net` is typed as `RelayNetPorts`;
- `createMailHost()` builds a relay WebSocket port;
- `RelayNetPorts` implements `open/upgrade/write/close/lookup/fetchViaRelay/connect/connected`;
- the core also emits `dns.lookup` (MX/SRV autodiscover) and `http.fetch` (ISPDB), not just TCP (`packages/core/src/autodiscover/handler.ts`).

The plan lists `TcpTlsPort`, `KeystorePort`, and `SqlitePort`, but no `DnsPort`, `HttpPort`, or `StoreClient` adapter. Without them, autodiscover may degrade or fail, and the store worker path remains OPFS-only.

**Fix:** add a concrete `packages/host-android` (in `sure-mail`) with:

- `AndroidNetPorts` implementing a new `NetPorts` interface;
- `AndroidStoreClient` implementing the existing `StoreClient`/`store.exec` protocol over the bridge;
- `AndroidDnsPort` and `AndroidHttpPort` (or bridge RPC equivalents);
- `AndroidKeystore` for account credentials/vault;
- a refactor of `host-web` from `RelayNetPorts` to a `NetPorts` interface.

Define the JS↔Kotlin RPC for each, and add parity tests against the Node host and relay.

### 4. The at-rest security model is undefined — and maps the wrong product

The plan says “Vault master key in `KeystorePort`” for `sure-mail`. But `sure-mail` has **no vault**. Its known issue is plaintext credential storage. `sure-agent-term` is the product with the scrypt vault.

So the plan is currently ambiguous about what is encrypted, what the Keystore protects, and whether the Android app is allowed to replace a passphrase with a device-bound key.

**Fix:** add `docs/threat-model.md` and decide:

- Does `KeystorePort` protect account credentials, the mail database, or a vault wrapping key?
- Is the mail body/DB encrypted at rest, or is Android FBE + app sandbox considered sufficient?
- Is a passphrase still required on cold start, or is biometric/device unlock the policy?
- What happens on key invalidation, screen-lock change, backup/restore, logout?
- `allowBackup=false` / `dataExtractionRules`; screenshot/task-switcher policy; WebView debugging; log redaction; crash/report policy.

Do not claim “hardened storage” until this is decided and tested.

### 5. Missing Android permissions/components for promised features

- **Updater:** `PackageInstaller` needs `REQUEST_INSTALL_PACKAGES` special access and user confirmation; it cannot silently update unless device-owner/privileged. The plan’s permission table omits it. Add `FileProvider`, immutable `PendingIntent`, same-signer check, `versionCode` comparison, and rollback behavior.
- **Foreground service:** `FOREGROUND_SERVICE_DATA_SYNC` is wrong for SSH. Android 15 imposes a time limit on `dataSync`; SSH is not a data sync. Use `specialUse` (with subtype) or another appropriate type, add the matching permission, and test Doze/battery/process death.
- **WebView:** `setDomStorageEnabled(true)` is required for the session-storage tab persistence; disable debugging in release; deny geolocation/camera/mic/file chooser by default; handle `onRenderProcessGone`; add CSP and a clear `shouldOverrideUrlLoading` allowlist.
- **Backup/data extraction:** `allowBackup`, `fullBackupContent`, `dataExtractionRules` are not mentioned.
- **Screenshots:** `FLAG_SECURE` and task-switcher masking are not mentioned.

**Fix:** add a capability → permission/component/runtime-prompt matrix, with exact manifest entries and tests.

### 6. Licensing contradiction: BusyBox is GPL

Rule 1 says MIT / Apache-2.0 / BSD / ISC only. M3 then proposes an “optional static `libbusybox.so` in `jniLibs/`.” BusyBox is GPL-2.0. Shipping it would make the APK GPL, not MIT-only.

**Fix:** remove BusyBox; use a permissively licensed shell/toybox approach or no busybox; add a third-party `NOTICE`/license scan to CI.

### 7. Release/version/manifest mechanics are underspecified and already fragile

Concrete defects:

- `sure-apk.json` `assetsDir` is `packages/ui/dist`, but the real build output is `packages/ui/dist-web`, and it also needs `core.wasm`, `store-worker.js`, `sqlite3.wasm`, `sqlite3-opfs-async-proxy.js`, and `index.html`.
- `npm run build:web` does not build the core; M2 must run the full `npm run build`.
- `versionName: "0.3.0"` / `versionCode: 300` are hardcoded. This stack has already been bitten by version drift. Derive from one source; make `versionCode` monotonic; add a `--check`.
- `latest.json` has no `versionCode`, ABI, `minSdk`, or signer identity. `sure-wasm-helper`’s manifest module already exists and should be reused, not reimplemented.
- `sure-mail`’s release workflow hardcodes six assets; adding the APK needs tests that desktop installers ignore unknown platform keys.
- `sure-apk sign` must not accept keystore passwords on argv. Use env/stdin and a protected CI environment.

**Fix:** add a `sure-apk.schema.json` with generated types/`--check`, reuse `@shing.wong/sure-wasm-helper/manifest`, define `versionCode`/ABI/signer fields, and add release-merge/update-selection tests.

### 8. WebView feature floor and binary transport are unproven

`minSdk 26` is not a WebView feature floor. `WebMessageListener`, binary messages (`WEB_MESSAGE_ARRAY_BUFFER`), module workers, OPFS, the SAH pool, COOP/COEP, and `crossOriginIsolated` vary by WebView provider/version. Some API 26 devices have old or unupdatable WebView.

The 20 MiB throughput test assumes binary messages; if array-buffer support is absent, the fallback is base64 and the throughput/memory assumptions change.

**Fix:** Phase 0 must produce a WebView feature matrix and a minimum-WebView policy, with a fail-closed unsupported screen (`E_ANDROID_WEBVIEW_UNSUPPORTED`). Test both binary and base64 paths.

### 9. The test/CI plan does not cover the promises

M1 promises an instrumented smoke test, but CI only lists Node tests, Gradle JVM tests, and a signed APK build. M0 targets API 26–35, while the existing rig is API 36 (`scripts/android-emulator.mjs`). There is no device matrix, no WebView-version matrix, no APK upgrade/rollback test, and no process-death test.

Also: the existing `mobile-testing.md` explicitly says the emulator is **not** a performance benchmark. M0’s throughput/latency experiments cannot be judged on it.

**Fix:** use the existing rig for functional tests, a physical device for performance, and a CI emulator job or device farm for instrumented tests. Cover API 26/30/33/36, x86_64/arm64, WebView versions, install/update/rollback, process death, rotation, 16 KB pages, and ABI splits.

---

## Important issues — fix before locking v0.1.0

- **TLS details:** specify SNI, `setEndpointIdentificationAlgorithm("HTTPS")`, STARTTLS buffered-byte handling, connect/handshake timeouts, cancellation, custom CA behavior, and a test-only self-signed flag. `network_security_config` does not govern raw `SSLSocket`, so cleartext must be enforced in the port.
- **Foreground/background policy:** mail sync is foreground-only unless explicitly scoped; no notifications/push. M3’s “survives backgrounding” must not imply surviving process death.
- **Rotation/process death:** unsaved compose state, WebView renderer crash, `onRenderProcessGone`, sessionStorage retention, and Activity recreation are not addressed.
- **M3 SSH/PTY scope:** `sure-agent-term` currently uses Node `ssh2` and `node-pty`; neither is available in an APK. A JNI PTY, SSH key storage, host-key verification, and terminal semantics are new work. The plan’s M3 is much larger than it reads.
- **Host-key verification:** `sure-agent-term` defers explicit SSH host-key UX to M5. Shipping an M3 SSH APK without basic known-hosts/TOFU would be a security regression. Either include it or do not ship SSH in M3.
- **SSH engine:** prefer pure-JVM `sshj`/MINA SSHD first to avoid NDK, ABI, and 16 KB page-size risk; use Rust `russh` only if measured needs justify it. If Rust, specify `cargo-ndk`, `arm64-v8a`/`x86_64`, and `-Wl,-z,max-page-size=16384`.
- **M3 shell:** `node-pty` cannot run; a JNI `forkpty`/`posix_openpt` spike is required. Android 10+ W^X and SELinux behavior must be measured.
- **ABI policy:** M3 lists arm64/x86_64 only; `minSdk 26` includes 32-bit devices. Decide whether to support `armeabi-v7a` or explicitly exclude it. Add per-ABI assets or a universal APK policy.
- **Claims:** “~95% reuse,” “zero Maven Central overhead,” and “reproducible APK build” are not measured. Source-in-npm avoids *publishing* to Maven Central, not resolving AndroidX/Google Maven. APK builds are not bit-reproducible by default. Either prove the claims or soften the language.
- **M1 scope:** bridge SDK + Kotlin runtime + CLI + signing + tests + docs + npm release is a large single milestone. Split M1 into M1a (shell + bridge + test harness) and M1b (ports, CLI, updater, signing, docs).
- **Build hygiene:** pin Gradle/AGP/Kotlin/JDK/`compileSdk`/build-tools; add dependency verification/lockfiles; add an offline build path; add a license scan.
- **M0 design:** expand the five experiments into a matrix; add a NO-GO fallback; commit evidence to `main`, not only a throwaway branch; define device classes and pass metrics.
- **M2 UI:** add Android-specific checks for IME/insets, edge-to-edge, rotation, font scale, TalkBack, dark mode, external links, downloads, file chooser, and visual baselines. The 24 browser baselines are not Android baselines.
- **M2 credentials:** if `KeystorePort` is meant to fix plaintext credential storage, specify the migration and the credential path; otherwise do not list `keystore` in the capability manifest.

---

## Concrete edits I would make to the plan

| Plan section | Change |
|---|---|
| §1 Charter | Add the spec/decision delta that supersedes the earlier decisions and the “launcher only” non-goal. |
| §3 Layout | Add `docs/threat-model.md`, `docs/compatibility.md`, `docs/licenses.md`, `sure-apk.schema.json`. |
| §4 Manifest | Add `compileSdk`, `abiFilters`, `versionCodeSource`, `fgsType`, `signing`, and an explicit `permissions` allowlist. |
| §5 Protocol | Add binary/array-buffer negotiation, per-message origin check, close/cancel, max frame, DNS/HTTP/SQLite RPC types, and error codes for unsupported WebView/PTY/install. |
| §6 M0 | Replace “5 experiments” with a matrix covering WebView features, SQL features, v5→v6 migration, TLS/STARTTLS, bridge binary/base64, IME/rotation, install/update, 16 KB, and at-rest storage. Add a NO-GO fallback. |
| §6 M1 | Split into M1a/M1b; add instrumented CI, license scan, dependency verification, and npm provenance. |
| §6 M2 | Define `packages/host-android` and the `NetPorts`/`StoreClient` refactor; fix `assetsDir` to `packages/ui/dist-web`; add the full asset list; derive versions; add Android E2E. |
| §6 M3 | Resolve host-key UX, FGS type, SSH engine, PTY/JNI, ABI, 16 KB, and remove BusyBox. |
| §7 Signing | Use env/stdin for passwords; protected environment; tag-only; versionCode/signer checks. |
| §8 Decisions | Add: at-rest encryption, minSdk/targetSdk/compileSdk, WebView floor, ABI policy, update UX, SQLite backend, and whether Android is now an explicit order. |

---

## Open decisions that need an owner answer

1. Is this a new order that supersedes the earlier decisions and the `sure-agent-term` “Android deferred to 1.0” statement?
2. Is the storage backend expected to be OPFS, bundled SQLite, or “whatever Phase 0 proves”?
3. Is app-sandbox + Android FBE acceptable, or is at-rest database encryption required?
4. `minSdk 26`/`targetSdk 35`/`compileSdk 35`, or move to API 36 now?
5. Is arm64-only acceptable for M2/M3, or must 32-bit devices work?
6. Is user-confirmed APK update acceptable, or is silent update a hard requirement? (Silent update is not generally possible without device-owner privileges.)
7. For M3 SSH, is pure-JVM acceptable, or is Rust `russh` a requirement?

---

## Bottom line

The plan’s instincts are right, and the Phase 0 gate is exactly the right way to de-risk Android. But the current draft understates the storage port, leaves the product adapter undefined, and contradicts the existing spec/roadmap without recording the change. Fix the P0 items — especially the spec delta, the SQLite proof, the `host-android` adapter, the at-rest model, the permission matrix, BusyBox, and release/version mechanics — and this becomes a credible M0 plan. Without those changes, M0 will produce evidence that does not answer the questions M1 depends on.
