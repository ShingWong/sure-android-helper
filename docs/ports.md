<!-- SPDX-License-Identifier: MIT -->
# Native ports (M1b)

This page documents the generic ports in `packages/android-runtime`. They carry
no product logic: a mail or terminal app composes them, supplies its own
policy values, and owns every product-specific decision.

## Capability surface

| Bridge port | Native class | Operations |
| --- | --- | --- |
| `keystore` | `KeystorePort` / `KeystoreHandler` | `get`, `set`, `delete`, `clear` |
| `tcp` | `TcpTlsPort` / `TcpTlsHandler` | `open`, `startTls`, chunk writes, `credit`, `close` |
| `dns` | `DnsPort` / `DnsHandler` | `lookup` (`A`, `AAAA`, `MX`, `SRV`, `TXT`) |
| `http` | `HttpPort` / `HttpHandler` | `fetch` |
| `sqlite` | `SqlitePort` / `SqliteHandler` | `open`, `exec`, `batch`, `transaction`, `pragma`, `close` |
| `lifecycle` | `ForegroundKeeper` / `ForegroundHandler` | `fgsStart`, `fgsStop` |
| `updater` | `ApkUpdater` / `UpdaterHandler` | `check`, `download`, `install` |
| `plugin:<name>` | `PluginRegistry` | consumer-owned operations |

The router dispatches request/response ports on a worker (`AsyncPortHandler`),
so a large database statement or a TLS handshake never blocks the WebView
worker. Long-running handlers complete the original request through
`BridgeAsyncResponder`. Incoming stream data still uses the existing binary or
base64 negotiation and the 256 KiB credit window.

## Dependencies

| Artifact | Version | License | Why |
| --- | --- | --- | --- |
| `androidx.sqlite:sqlite-bundled` | `2.6.1` (SQLite 3.50.1) | Apache-2.0 | M0-locked bundled modern SQLite |
| `dnsjava:dnsjava` | `3.6.3` | BSD-2-Clause | Android has no platform MX/SRV/TXT resolver |
| `org.slf4j:slf4j-api` | `1.7.36` (transitive) | MIT | dnsjava logging facade; no binding is shipped |

Both direct dependencies are pinned in `packages/android-runtime/build.gradle.kts`
and their artifacts, metadata, and transitive POMs are pinned by SHA-256 in
`gradle/verification-metadata.xml`.

## Keystore

- One non-exportable AES-256-GCM key (`sure.keystore.aes.v1`) in
  `AndroidKeyStore`. The key is created on first write and is not user-auth
  gated.
- Ciphertext envelopes are `version || IV(12) || ciphertext+tag` in
  `noBackupFilesDir/sure-keystore`. That directory is excluded from cloud backup
  and device transfer by construction, in addition to the manifest backup rules.
- Names match `[A-Za-z0-9][A-Za-z0-9._-]{0,127}`; values are capped at 64 KiB
  and the store at 128 entries. Writes are atomic (temporary file + rename).
- A decrypt failure is explicit and terminal for the affected data:
  - an invalidated/unreadable key clears the whole store and reports
    `E_ANDROID_KEYSTORE` so the consumer can prompt for re-entry;
  - an authentication-tag failure deletes that one record and reports
    `E_ANDROID_KEYSTORE`.
- There is no plaintext fallback, no key export, and no value logging.

## TCP/TLS

`TcpTlsPort` is TLS-only. `open` accepts exactly one mode:

- `tls=true` — implicit TLS (for example, an implicit-TLS submission endpoint);
- `startTls=true` — a plaintext connection that exists only for the explicit
  upgrade, and only on a port listed in `TcpTlsConfig.startTlsPorts`.

`startTlsPorts` is empty by default. The consuming app declares the ports it
supports (for example, its protocol's submission port) at construction time;
the runtime never guesses a product's port. Any other plaintext connection is
rejected with `E_ANDROID_TCP_CONNECT`.

Enforcement:

- `SSLContext.getDefault()` (system trust store) only. There is no trust-all
  manager and no certificate-error callback that can continue.
- `SSLParameters.endpointIdentificationAlgorithm = "HTTPS"`; DNS server names
  also set SNI. Literal addresses skip SNI but keep HTTPS endpoint
  identification.
- Connect, handshake, and read timeouts; close cancels blocked reads.
- Reads are capped at 64 KiB chunks and paused when the page's 256 KiB
  outbound credit is exhausted. A chunk larger than the negotiated frame cap is
  rejected with `E_ANDROID_FRAME_TOO_LARGE`.
- Errors: `E_ANDROID_TCP_CONNECT` (connect/timeout/cleartext rejection),
  `E_ANDROID_TLS_VERIFY` (handshake, certificate, hostname), and
  `E_ANDROID_TCP_CLOSED` (closed/EOF or a failed write).
- `startTls` pauses the reader, captures any bytes it had already buffered, and
  wraps the upgraded input with `PrefixInputStream` so no post-reply bytes are
  lost. Bytes buffered before the TLS handshake are plaintext by definition;
  the TLS socket owns all decrypted post-handshake application data.

## DNS

- `dnsjava` queries the active network's configured DNS servers (from
  `LinkProperties`); if the platform exposes none, it falls back to dnsjava's
  discovery. A missing `ACCESS_NETWORK_STATE` permission degrades to that
  fallback rather than opening a different resolver.
- One bounded cache (10 min positive, 5 min negative), a per-server timeout,
  and an outer future deadline. Answers are capped at 32 records and the result
  includes `truncated` when more were returned.
- Names are validated (length, labels, character set, service labels such as
  `_service._tcp` are allowed). Unsupported types and resolver failures report
  `E_ANDROID_DNS_FAILED`.
- The test suite uses dnsjava record fixtures only; no public MX/SRV discovery is
  claimed.

## HTTP

- HTTPS only; cleartext, `file:`, and userinfo URLs are rejected with
  `E_ANDROID_HTTP_FAILED`.
- Redirects are followed manually, capped at five, and must stay on HTTPS.
- Response bodies stop at `maxBytes` and report `truncated`; request bodies and
  headers are capped. `Host`, `Content-Length`, and hop-by-hop headers are
  dropped or rejected.
- Platform trust store + default hostname verifier; fail-closed TLS. Header
  values and credentials are never logged.

## SQLite

- Bundled `androidx.sqlite:sqlite-bundled` (SQLite 3.50.1). Databases are
  created in `noBackupFilesDir/sure-sqlite`.
- `exec` accepts one statement with parameters, or a multi-statement script
  without parameters. `batch`/`transaction` accept `{sql, params}[]`; with
  `transaction=true` the batch runs under `BEGIN IMMEDIATE` and rolls back on
  any failure.
- The splitter understands trigger bodies (`CREATE TRIGGER ... BEGIN ... END`),
  `CASE ... END` inside a trigger, `--`/`/* */` comments, and quoted semicolons
  in `'...'`, `"..."`, `` `...` ``, and `[...]`.
- FTS5, `RETURNING`, JSON1, `pragma_table_info`, `pragma_foreign_key_check`,
  `changes()`, and `last_insert_rowid()` pass through unchanged.
- Result shape: `{columns, rows, changes, lastInsertRowId}`. BLOB values are
  base64 strings; parameters accept null, boolean, number, string, or
  `{base64}` for a blob.
- Per-handle single-worker execution plus an outer timeout; every failure is
  reported as `E_ANDROID_SQLITE` without SQL text, parameter values, or paths.
  A caller-visible timeout does not guarantee the native call has already
  returned, but it stops the bridge from hanging indefinitely.

## Foreground keeper

- `ForegroundKeeperService` is declared with
  `android:foregroundServiceType="specialUse"` and a generic subtype property.
  It creates a low-importance notification channel and returns
  `START_NOT_STICKY`.
- API 33+ requires `POST_NOTIFICATIONS`; `start` fails with
  `E_ANDROID_FOREGROUND` before starting the service if the permission is not
  granted. The host activity requests it; the port does not show permission UI.
- **Honest limitation:** a foreground service reduces idle kills. It cannot
  survive an OS process death, force-stop, or memory pressure. Restarting the
  service would not restore a consumer's in-memory session, so the port does not
  pretend it can. Consumers must reconnect and surface that state.

## Updater

`latest.json` (unknown fields are ignored):

```json
{
  "versionCode": 42,
  "versionName": "1.2.3",
  "url": "https://example.com/app.apk",
  "sha256": "<64 hex characters>",
  "sizeBytes": 2048,
  "signerSha256": "<optional 64 hex characters>"
}
```

`apkUrl`, `apkSha256`, and `size` are accepted aliases. The updater accepts
both the canonical `sure-apk merge-manifest` shape
(`{"version":...,"assets":{"android-apk":{...}}}`) and the flat fixture shape.
The flow is deliberately split:

1. `check` fetches the manifest (HTTPS, 128 KiB cap) and reports whether the
   `versionCode` is newer. It does not download.
2. `download` fetches the APK (HTTPS, 64 MiB cap, redirect cap), computes
   SHA-256 while streaming, and deletes the file if the digest or size does not
   match (`E_ANDROID_UPDATE_HASH`).
3. `install` re-checks the monotonic `versionCode`, the package name, and the APK
   signing-certificate set against the installed app (optional
   `signerSha256` pin), then opens a `PackageInstaller` session and commits it
   with an explicit `PendingIntent` that is mutable on Android 12+ (the system
   writes `EXTRA_STATUS`/`EXTRA_INTENT` into it). The receiver launches the
   confirmation intent on `STATUS_PENDING_USER_ACTION`; the system dialog is the
   final authority, and there is no silent install.
4. If "install unknown apps" is not granted, the call fails with
   `E_ANDROID_INSTALL_PERMISSION`. The runtime never bypasses that check and
   never uses a root or shell install.

The verified file is also exposed through the declared `FileProvider`
authority `${applicationId}.sure.updates` (`res/xml/file_paths.xml`).

## Plugin registry

`PluginRegistry` maps a consumer-owned `SurePlugin` to `plugin:<name>`. Names
are 1–64 characters from `[A-Za-z0-9._-]`, must start alphanumeric, and cannot
collide. The registry owns only registration, delegation, and closing; it has no
product behavior. A plugin's unknown operation fails with
`E_ANDROID_CAPABILITY_DISABLED`.

## Manifest hydration

A library manifest merges unconditionally, so the runtime declares components
but **not** capability permissions. The `sure-apk` template adds these when the
consumer's `capabilities` array selects the port:

| Capability | Permissions to hydrate |
| --- | --- |
| `tcp-tls`, `dns`, `http`, `updater` | `android.permission.INTERNET`, `android.permission.ACCESS_NETWORK_STATE` |
| `foreground-service` | `android.permission.FOREGROUND_SERVICE`, `android.permission.FOREGROUND_SERVICE_SPECIAL_USE`, `android.permission.POST_NOTIFICATIONS` |
| `updater` | `android.permission.REQUEST_INSTALL_PACKAGES` |

Already declared by the library manifest: `SureWebViewActivity`,
`ForegroundKeeperService`, `UpdateInstallReceiver` (not exported), and the
`FileProvider` authority `${applicationId}.sure.updates`. Keystore and SQLite
need no Android permission.

## Runtime wiring

The generated `MainActivity` calls `GenericPorts.handlers(this, setOf(...))`
with exactly the manifest's declared capabilities. `tcp-tls` maps to the `tcp`
bridge port and `foreground-service` maps to `lifecycle`; the other capability
names are the port names. No capability means no native handler, so the bridge
fails closed with `E_ANDROID_CAPABILITY_DISABLED`.

A consumer that needs explicit STARTTLS ports or a product plugin overrides
`bridgeHandlers()` (or passes a configured `TcpTlsConfig`/`PluginRegistry` to
`GenericPorts.handlers`). The generic default allows no STARTTLS port and
registers no plugin.

## Error additions

M1b adds `E_ANDROID_FOREGROUND` (foreground-service permission/start failure) to
the stable set. All other port failures reuse the reserved M1b codes listed in
[`errors.md`](errors.md).

## Verification status

- JVM tests cover the SQL splitter (triggers, `CASE`, quotes, comments),
  TCP/TLS host and SNI policy, STARTTLS buffered-byte helper, byte-based read
  credit and one-grant-one-chunk backpressure, chunk/frame caps, outbound-queue
  cleanup, Keystore name/size/envelope policy, DNS validation and record
  mapping, HTTP URL and header/body policy, the exact `sure-apk` nested
  `latest.json` fixture, monotonic version, SHA-256 vectors, signer sets, and
  plugin registration.
- Instrumented tests cover bundled SQLite (FTS5, `RETURNING`, JSON1, pragmas,
  transactions, persistence) and Android Keystore round-trips/non-exportability.
- The installer receiver's `STATUS_PENDING_USER_ACTION` handling and the
  Android 12+ mutable callback are covered by source-contract checks; the actual
  system consent UI remains a MANUAL physical-device check.
- Not verified here: live TLS/DNS/HTTP servers, PackageInstaller's user-facing
  consent UI, notification-permission UX, physical-device performance, and an
  actual installed-APK update. Those remain product-level and MANUAL/OPEN items.
