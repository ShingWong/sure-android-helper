<!-- SPDX-License-Identifier: MIT -->
# Threat model (M1a/M1b scope)

M1a is the shell/bridge foundation; M1b adds the generic native ports and the
updater. This page records the controls that are actually present and the ones
still deferred.

## Assets in scope

- Bundled UI/WASM assets.
- The WebView JavaScript context and the `sureBridge` message channel.
- App-private storage and the Android Keystore boundary (no secrets are stored
  by M1a itself).
- The future APK update path (implemented in M1b; release not claimed).

## Controls implemented in M1a

| Threat | Control |
| --- | --- |
| Remote or `file:` content impersonating the app | Assets only through `WebViewAssetLoader` on the asset origin; non-asset requests return `403`; local file and content access disabled. |
| Cross-origin script talking to the bridge | Listener scoped to the asset origin plus a per-message `sourceOrigin` assertion; `E_ANDROID_ORIGIN_DENIED`. |
| Injected script or remote code | Strict CSP without `unsafe-eval` or remote script, no remote navigation, no mixed content, release debugging off. |
| TLS downgrade | WebView `onReceivedSslError` always cancels; `TcpTlsPort` enforces SNI, `HTTPS` endpoint identification, fail-closed trust/hostname checks, and buffered-byte preservation across STARTTLS. |
| Native code execution from page content | No `@JavascriptInterface`; the only surface is the bounded message listener. |
| Oversized or malformed messages | Payload cap, control-envelope cap, 4 KiB binary header cap, credit window, stable protocol errors. |
| Backups or device transfer copying app data | `allowBackup="false"`, explicit `dataExtractionRules`, and `fullBackupContent` exclusions. |
| Crash from renderer death | `onRenderProcessGone` removes/destroys the dead WebView and shows an explicit reload UI. |
| Log leakage | No payload, secret, or exception-text logging; debug console logs omit message text and are disabled in release. |
| Clipboard/screenshot exposure | Not implemented. `FLAG_SECURE` remains a consumer/UI policy decision. |
| At-rest secret storage | `KeystorePort` uses a non-exportable AES-256-GCM key with invalidated-key handling; the logout wipe and key-rotation policy remain consumer-owned. |
| Update substitution | `ApkUpdater` verifies package name, SHA-256, same signer, and monotonic `versionCode` before the user-confirmed `PackageInstaller` flow. The unknown-sources/consent UX is MANUAL. |

## Implemented in M1b

- Android Keystore AES-256-GCM storage with invalidated-key handling
  (`KeystorePort`); the logout wipe and key-rotation policy remain
  consumer-owned.
- Bundled SQLite in `noBackupFilesDir` with backup exclusion; full SQLCipher
  database encryption is deliberately not required.
- Update verification (package name, SHA-256, same signer, monotonic
  `versionCode`) and the user-confirmed `PackageInstaller` flow. The consent
  UI and unknown-sources flow remain MANUAL checks.
- Raw `SSLSocket` TLS enforcement (SNI, endpoint identification, STARTTLS byte
  preservation) in `TcpTlsPort`.

## Still deferred

- `FLAG_SECURE` policy for sensitive screens; this is a consumer/UI decision.
- Logout wipe and key-rotation policy for consumer-owned secrets.
- Physical-device update UX, OS/OOM renderer recovery, and physical-arm64
  performance evidence.
- A published release artifact and the owner's signing keys.

No claim in this document implies a released APK or a completed release gate.
