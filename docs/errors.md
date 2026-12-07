<!-- SPDX-License-Identifier: MIT -->
# Stable error codes

Every public failure carries a `code` beginning `E_ANDROID_`. Codes are part of
the bridge contract and must not be renamed without a compatibility note.

## Implemented by M1a

| Code | Meaning |
| --- | --- |
| `E_ANDROID_WEBVIEW_UNSUPPORTED` | The provider lacks `WEB_MESSAGE_LISTENER`; the shell shows the unsupported screen. |
| `E_ANDROID_ORIGIN_DENIED` | A message arrived from an origin other than the pinned asset origin. |
| `E_ANDROID_CAPABILITY_DISABLED` | No handler is registered for the requested port or operation. |
| `E_ANDROID_BRIDGE_CLOSED` | The router or port was closed before the operation completed. |
| `E_ANDROID_FRAME_TOO_LARGE` | A control envelope, chunk, or binary frame exceeded its cap. |
| `E_ANDROID_BRIDGE_PROTOCOL` | Malformed JSON, framing, header, or envelope. |
| `E_ANDROID_BRIDGE_TIMEOUT` | The JS client's request timer expired; it also sends `bridge:cancel`. |
| `E_ANDROID_BRIDGE_CANCELLED` | The caller aborted an in-flight request or stream write. |
| `E_ANDROID_INTERNAL` | An unexpected handler failure; the message is deliberately generic. |

## Implemented by M1b native ports

The details, limits, and verification status are in [`ports.md`](ports.md).

| Code | Meaning |
| --- | --- |
| `E_ANDROID_TCP_CONNECT` | Connect, timeout, cleartext rejection, or a rejected STARTTLS port. |
| `E_ANDROID_TLS_VERIFY` | TLS handshake, certificate, or hostname verification failed. |
| `E_ANDROID_TCP_CLOSED` | The stream is closed, reached EOF, or a write failed. |
| `E_ANDROID_DNS_FAILED` | Name/type validation or resolver failure (including timeout). |
| `E_ANDROID_HTTP_FAILED` | Non-HTTPS URL, redirect, header, body-cap, or fetch failure. |
| `E_ANDROID_KEYSTORE` | Keystore unavailable, invalid value/name, or an invalidated key. |
| `E_ANDROID_SQLITE` | Open/statement/batch failure, timeout, or a closed handle. |
| `E_ANDROID_UPDATE_HASH` | Download size or SHA-256 did not match. |
| `E_ANDROID_UPDATE_SIGNER` | Candidate APK signer set differs from the installed app or the pin. |
| `E_ANDROID_UPDATE_VERSION` | `versionCode` is not strictly newer than the installed app. |
| `E_ANDROID_INSTALL_PERMISSION` | "Install unknown apps" is not granted or the installer session failed. |
| `E_ANDROID_MANIFEST_INVALID` | `latest.json` is missing, malformed, non-HTTPS, or names the wrong package. |
| `E_ANDROID_FOREGROUND` | Notification permission is missing or the foreground service could not start. |

## CLI and signing (M1b)

These codes are emitted by `sure-apk`; they are not bridge errors.

| Code | Meaning |
| --- | --- |
| `E_ANDROID_CLI_ARG` | Unknown/malformed argument, or a secret supplied on argv. |
| `E_ANDROID_CLI_IO` | Manifest, template, work directory, or APK file I/O failure. |
| `E_ANDROID_SIGNING` | Missing keystore material, `apksigner` failure, or an unverifiable signature. |
| `E_ANDROID_VERIFY` | APK/manifest/`latest.json` verification failed (hash, signer, SDK, ABI, version, 16 KB alignment). |

## Shape

```json
{ "id": 7, "ok": false, "code": "E_ANDROID_ORIGIN_DENIED", "message": "origin is not allowed" }
```

Unsolicited failures use an event envelope:

```json
{ "event": "error", "port": "bridge", "params": { "code": "E_ANDROID_BRIDGE_PROTOCOL", "message": "message is not valid JSON" } }
```

Messages never contain user payloads, secrets, file paths, or exception text
from an unexpected failure.
