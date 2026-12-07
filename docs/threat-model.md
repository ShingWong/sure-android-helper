<!-- SPDX-License-Identifier: MIT -->
# Threat model (M1a scope)

M1a is a shell/bridge foundation. It stores no credentials, opens no native
sockets, and implements no updater. This page records the controls that are
actually present and the ones deferred to M1b.

## Assets in scope

- Bundled UI/WASM assets.
- The WebView JavaScript context and the `sureBridge` message channel.
- App-private storage and the Android Keystore boundary (no secrets are stored
  by M1a itself).
- The future APK update path (not implemented in M1a).

## Controls implemented in M1a

| Threat | Control |
| --- | --- |
| Remote or `file:` content impersonating the app | Assets only through `WebViewAssetLoader` on the asset origin; non-asset requests return `403`; local file and content access disabled. |
| Cross-origin script talking to the bridge | Listener scoped to the asset origin plus a per-message `sourceOrigin` assertion; `E_ANDROID_ORIGIN_DENIED`. |
| Injected script or remote code | Strict CSP without `unsafe-eval` or remote script, no remote navigation, no mixed content, release debugging off. |
| TLS downgrade from WebView navigation | `onReceivedSslError` always cancels. Raw socket TLS is an M1b port. |
| Native code execution from page content | No `@JavascriptInterface`; the only surface is the bounded message listener. |
| Oversized or malformed messages | Payload cap, control-envelope cap, 4 KiB binary header cap, credit window, stable protocol errors. |
| Backups or device transfer copying app data | `allowBackup="false"`, explicit `dataExtractionRules`, and `fullBackupContent` exclusions. |
| Crash from renderer death | `onRenderProcessGone` removes/destroys the dead WebView and shows an explicit reload UI. |
| Log leakage | No payload, secret, or exception-text logging; debug console logs omit message text and are disabled in release. |
| Clipboard/screenshot exposure | Not implemented in M1a. `FLAG_SECURE` policy is deferred to M1b. |
| At-rest secret storage | Not implemented in M1a. `KeystorePort` AES-256-GCM and logout wipe are M1b. |
| Update substitution | Not implemented in M1a. SHA-256, same-signer, and monotonic `versionCode` checks are M1b. |

## Deferred to M1b and later

- Android Keystore AES-256-GCM key policy, re-key/invalidation behavior, and
  logout wipe.
- Bundled SQLite encryption boundary and backup exclusion verification for the
  actual database files.
- `FLAG_SECURE` policy for sensitive screens.
- Update hash/signer/version checks, `PackageInstaller` consent, and the
  unknown-sources flow.
- Raw `SSLSocket` TLS enforcement (SNI, endpoint identification, STARTTLS byte
  preservation) for `TcpTlsPort`.

No claim in this document implies a released APK or a hardened storage layer;
those require M1b evidence and a release gate.
