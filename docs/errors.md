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

## Reserved for M1b native ports

These codes are defined in `BridgeErrors` but no M1b port is implemented in
M1a. Calls to those ports fail closed with `E_ANDROID_CAPABILITY_DISABLED`.

- `E_ANDROID_TCP_CONNECT`, `E_ANDROID_TLS_VERIFY`, `E_ANDROID_TCP_CLOSED`
- `E_ANDROID_DNS_FAILED`, `E_ANDROID_HTTP_FAILED`
- `E_ANDROID_KEYSTORE`, `E_ANDROID_SQLITE`
- `E_ANDROID_UPDATE_HASH`, `E_ANDROID_UPDATE_SIGNER`, `E_ANDROID_UPDATE_VERSION`
- `E_ANDROID_INSTALL_PERMISSION`, `E_ANDROID_MANIFEST_INVALID`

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
