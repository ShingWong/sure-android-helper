<!-- SPDX-License-Identifier: MIT -->
# AGENTS.md — working on sure-android-helper

`sure-android-helper` is the **generic Android platform host** for Project Sure
web/WASM apps. It packages a product's built UI and `core.wasm` into a hardened,
sideloadable APK and supplies generic native ports. It is the Android twin of
`@shing.wong/sure-wasm-helper`.

> **Current phase: M1b split.** Stage 0, M0, and M1a are complete. The M1b CLI
> half (schema, `sure-apk`, Gradle template, release scaffolding, docs) is
> implemented on `feat/m1b-cli`; the generic native ports and SQLite
> conformance are owned by the ports branch. Do not claim a published package,
> APK, tag, or release before it exists.

## Non-negotiable rules

1. **No product logic.** This repository must never learn mail, IMAP, SMTP,
   MIME, threads, drafts, terminals, xterm, PTYs, SSH, or any product-specific
   manifest URL, account, path, or command. Keep bridge operations, wire
   messages, and native ports opaque and generic. Product adapters live in
   `sure-mail/packages/host-android` and
   `sure-agent-term/packages/host-android-plugin`. Conversely, generic Sure
   packages (`sure-ui`, `sure-store`, `sure-wasm-helper`, …) must not learn
   Android, WebView, APK, or Keystore concepts. One narrow exception is the
   shared release-manifest schema: it stays generic and extensible, while
   Android-specific metadata (`versionCode`, ABI, `minSdk`, signer) is defined
   and validated here.
2. **Permissive licenses only.** Every first-party source, test, script, Gradle
   file, XML, shell file, and Markdown file carries `SPDX-License-Identifier:
   MIT`, and every SPDX header matches the root `LICENSE`. Third-party
   dependencies must be MIT / Apache-2.0 / BSD / ISC. Zero GPL/LGPL/AGPL.
   **No BusyBox.** A generated `NOTICE` and CI license scan are part of every
   release; distributed APKs include the third-party notices (including the
   Apache-2.0 `sqlite-wasm`/AndroidX components).
3. **Stage 0 before M0.** Android is a new program decision. Do not write M0
   code until the Stage 0 decision/spec delta described in `BUILD-PLAN.md` is
   recorded in the owning product repositories and the hub, and the hub
   registers this part. Keep the plan and the spec delta consistent; a spec
   change and its manifest update land together, and the hub index is checked
   rather than hand-waved.
4. **Fail-closed WebView security.** Serve bundled assets only through
   `WebViewAssetLoader` on `https://appassets.androidplatform.net/`; never
   `file://`. Keep file/content access, universal file-URL access, mixed
   content, remote navigation, camera/mic/geolocation, and release WebView
   debugging disabled. `onReceivedSslError` always cancels. External links leave
   the privileged WebView. `onRenderProcessGone` must recover or show an
   explicit error, never crash the app.
5. **The bridge is a public contract.** Register it only with
   `WebViewCompat.addWebMessageListener` scoped to the app origin; verify
   `sourceOrigin` on every message. Preserve binary/base64 negotiation, frame
   caps, credit-window backpressure, cancellation, close semantics, and stable
   `E_ANDROID_*` error codes. A wire or API change updates
   `docs/bridge-protocol.md` and `docs/errors.md` in the same change.
6. **Storage is a modern-SQLite capability floor, not “SQLite.”**
   `sqlite3.wasm`/OPFS is allowed only if the M0 WebView tests pass. Otherwise
   use bundled modern SQLite. Never use API-26 framework SQLite. The native port
   must support the SQL surface Sure stack stores require: external-content FTS5
   plus triggers, `RETURNING` as row-producing, JSON1, `pragma_*` result sets
   (`pragma_table_info`, `pragma_foreign_key_check`), multi-statement DDL,
   `changes`/`insertId`, and transaction scope. Add conformance and
   `node:sqlite` parity tests against a consumer's real store contract. Do not
   fork a product schema or a generic Sure UI control into this repository; the
   owning storage contract and the product own them.
7. **No secrets in argv, logs, crashes, or backups.** CLI keystore passwords come
   from environment variables or stdin only. Do not log user content,
   credentials, tokens, payload bytes, or keys. Keep `allowBackup="false"`,
   explicit backup/data-extraction exclusions, a `FLAG_SECURE` policy, and
   Keystore invalidation/logout rules in `docs/threat-model.md`.
8. **Evidence before claims.** Every runtime assumption is proved by the M0
   matrix and committed to `docs/phase0-android-spike.md`. Do not claim
   “reproducible,” “95% reused,” “silent update,” “survives process death,” or
   “hardened storage” without a measurement or an explicit limitation. M0 runs
   on a throwaway branch; its final evidence lands on `main`.
9. **Tests before commit.** `npm run verify` (and the Gradle/emulator jobs it
   orchestrates) must pass. Never leave a skipped test, a fake success path, or
   a loosened assertion. Make flaky gates deterministic.
10. **Docs are part of the contract.** A change under `packages/*/src/`, a
    schema, a manifest, or a build/release script requires the mapped document
    update. `BUILD-PLAN.md` is the authoritative plan;
    `BUILD-PLAN-REVIEW.md` is the review record — do not rewrite history, add a
    revision note instead.
11. **No TODOs in shipped code.** Implement it, or record the honest limitation
    in `docs/design.md` / `docs/compatibility.md`.
12. **Public-repo hygiene.** This is a public MIT repository. Never commit real
    user content, accounts, credentials, keystores, customer data, private
    terms, internal hosts, environment paths, or private Sure roadmaps. Use
    neutral fixtures (`example.com`, loopback, synthetic data) and redact
    phase-0 evidence.

## Stack contract

- **Recall before re-derive.** Query the project's own knowledge base first,
  using the project's configured recall tooling. If it is missing or empty,
  report that explicitly; do not silently substitute the cross-project hub
  knowledge base. The hub is the only cross-project store and must not absorb
  another project's private context.
- **Docs currency.** `npm run verify:docs -- --base <ref>` (via
  `scripts/verify-docs.mjs`) checks the link graph and the change→document map.
  The `githooks/pre-commit` hook is the fast local check; run
  `git config core.hooksPath githooks` once per checkout. A change under
  `packages/*/src/`, a schema, a manifest, or a build/release script requires
  its mapped doc update.
- **Versions and reuse.** Cross-project dependencies declare a tested version
  range; CI fails outside it. Do not vendor another project's runtime code; pin
  a package instead. A public contract change (bridge protocol, manifest schema,
  error code, Kotlin API) requires a version bump, a compatibility note, and
  updated fixtures/evidence. The hub records the pinned version in its index or
  the relevant contract file.
- **Evidence.** A `hardened` claim links to evidence that runs in CI. A skipped
  test is not a pass; reports distinguish pass/skip/fail. Every invariant has a
  unique ID and status, and every unknown is an `OPEN-*` item with an owner and
  date. M0 evidence is committed to `docs/phase0-android-spike.md`.
- **CI gate.** Keep `.github/workflows/ci-gate.yml` pinned to the shared
  `ShingWong/sure-ci-gate` SHA in both `uses:` and `gate-ref:`. Fix a finding or
  add it to `.security-gate.json` with file + exact label + match + reason; an
  allow entry may never authorize a credential. Pin bumps are coordinated
  across every caller at once. This repository does not vendor the AGPL
  scanner.
- **Exceptions.** A deviation from a stack invariant is a dated exception entry
  with an owner, a reason, and a removal plan; an expired exception fails the
  gate. Do not hide a deviation in a comment or an allow-list.
- **Brains are local-only.** `.positronic/` is per-checkout memory and is
  ignored at every level. A pre-commit hook and the `Repository hygiene` CI job
  reject tracked or historical `.positronic`/`memory.db` files. Never add,
  copy, or force-add a brain to this public repository.
- **Fixtures.** Tests use temporary directories and neutral paths; no real
  accounts, user content, internal hosts, or secrets. The structural scan and
  pinned reusable gate are authoritative.

## Boundary examples

| Change | Where it belongs |
| --- | --- |
| Hardened WebView, bridge framing, credit window, generic TLS/DNS/HTTP/Keystore/SQLite ports | **this repo** |
| `sure-apk` manifest schema, Gradle template, signing/update release mechanics | **this repo** |
| IMAP/SMTP autodiscover, mail account model, message sanitization | `sure-mail` |
| SSH2, terminal PTY, xterm extra-key bar, terminal session semantics | `sure-agent-term` |
| A bridge op that only makes sense for mail or terminal | **not here** — add a product-local plugin |

If a generic change starts to mention a product, stop and design a generic port
instead.

## Layout

```text
BUILD-PLAN.md                 authoritative milestones and locked decisions
BUILD-PLAN-REVIEW.md          independent review record
README.md                     public overview and target workflow
AGENTS.md                     this guide
LICENSE                       MIT
.github/workflows/ci-gate.yml pinned shared Security gate
.github/workflows/repo-hygiene.yml no-brain guard
schema/sure-apk.schema.json   canonical consumer manifest
packages/bridge-js/           zero-dep TypeScript bridge client
packages/android-runtime/     Kotlin runtime library + manifests/resources
packages/cli/                 sure-apk CLI
template/                     pinned Gradle app template
scripts/                      verify, verify:docs, schema, license and release gates
githooks/                     pre-commit docs/structural checks
docs/                         design, threat model, bridge, compatibility, errors, phase 0
```

## Conventions

- **TypeScript:** ESM, Node 22, strict mode, zero runtime dependencies unless
  explicitly justified. `bridge-js` must remain usable in a WebView and under
  `node --test` with a deterministic mock `WebMessagePort`.
- **Kotlin:** package `com.shingwong.sure.android`; API-29 floor (M0 applied
  the documented fallback from API 26), compile/target 36; no GMS/Firebase.
  Runtime code, tests, fixtures, and contract docs must stay product-neutral;
  the README may name the consumers.
- **ABI:** release APKs are `arm64-v8a`; `x86_64` is for emulator/dev. 32-bit
  `armeabi-v7a` is explicitly excluded unless the owner changes
  `docs/compatibility.md`.
- **Native libraries:** every bundled `.so` must pass the 16 KB page-alignment
  check. Prefer pure-JVM SSH (M3) over NDK; use Rust only with a measured reason.
- **Android permissions:** add one only with a capability, a documented runtime
  prompt, and a matrix update. `REQUEST_INSTALL_PACKAGES` is for the updater
  only; `specialUse` FGS is not a generic background-execution permission.
- **Errors:** public errors carry a stable `.code` beginning `E_ANDROID_`; every
  code is listed in `docs/errors.md`.
- **Pinned toolchain:** Gradle, AGP, Kotlin, JDK, `compileSdk`, build-tools, and
  AndroidX versions are pinned and verified via
  `gradle/verification-metadata.xml`. Do not add an unpinned dependency.
- **No servers:** this host does not open a loopback HTTP/relay server on the
  phone. Direct sockets and the WebView bridge are the transport.
- **No HTML string sinks:** bridge/runtime code must not use `innerHTML`,
  `outerHTML`, `insertAdjacentHTML`, or `document.write`; the product UI owns
  rendering and escaping.

## Commands

These become available as M1 lands. Until `package.json` and the Gradle wrapper
exist, use the scripts under `scripts/` as they are added.

```bash
npm install
npm run build
npm test
npm run verify          # JS + CLI + Gradle JVM + schema/license/docs gates
npm run verify:docs -- --base <ref>
node scripts/verify.mjs
git config core.hooksPath githooks
```

CI must keep `.github/workflows/ci-gate.yml` pinned to the shared
`ShingWong/sure-ci-gate` SHA. Do not replace it with an unpinned branch, and do
not weaken the gate to make a change pass. `SURE_SECURITY_TOKEN` is optional;
without it only the public structural rules run.

Android/Gradle:

```bash
./gradlew :android-runtime:test
./gradlew :android-runtime:connectedAndroidTest   # emulator/device
```

CLI (M1b+):

```bash
npx sure-apk --help
npx sure-apk init
npx sure-apk build
npx sure-apk sign            # secrets via env/stdin only
npx sure-apk verify
npx sure-apk manifest --apk dist/app-release.apk --tag v0.3.0
npx sure-apk merge-manifest --out dist/latest.json dist/latest-*.json
```

## Scope discipline

The current phase is **M1b split**. Stage 0, M0, M1a, M1b, M2, and M3 are
sequential; do not claim a later milestone when only its plan exists. In
particular:

- No M0 code before the Stage 0 spec/decision delta is merged.
- No M1 release before M0 has an explicit GO and committed evidence.
- No M2 APK until `sure-mail`'s `packages/host-android` passes store and network
  parity tests.
- No M3 SSH APK until host-key/TOFU verification exists and the SSH/PTY spike
  has measured results; local PTY is optional and must not be faked.

## Review gates

1. **Stage 0:** spec/decision delta merged in the owning product repositories
   and registered in the hub.
2. **M0:** all matrix experiments measured; evidence committed; explicit
   GO/NO-GO; NO-GO fallbacks recorded in `docs/compatibility.md`.
3. **M1a:** shell + bridge + mock-port tests + instrumented smoke CI.
4. **M1b:** ports + SQLite conformance + CLI + signing + docs + npm `v0.1.0`.
5. **M2/M3:** product E2E, update/rollback, process-death persistence, and
   product release evidence.

Before merging a security-sensitive change, check: origin pinning, no
`file://`, TLS fail-closed, no payload logs, backup/screenshot rules, permission
justification, update hash/signer/version checks, 16 KB alignment, and license
scan.

## Session state

After each milestone, record phase, decisions, commands, test counts (pass /
skip / fail), measured metrics (bridge throughput/latency, APK size, startup,
query timings), and open risks. M0 evidence belongs in
`docs/phase0-android-spike.md`; do not leave it only on a throwaway branch.
