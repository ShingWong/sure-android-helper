<!-- SPDX-License-Identifier: MIT -->
# Bridge wire contract (M1a)

This is the canonical M1a wire contract implemented by
`packages/bridge-js` and `packages/android-runtime/.../BridgeRouter.kt`. The
architecture rationale and test scope are in [`design.md`](design.md).

## Endpoint and origin

`WebViewCompat.addWebMessageListener` exposes one object named `sureBridge` to
the page. It is scoped to `https://appassets.androidplatform.net` and the
native side re-asserts `sourceOrigin` for every message. A message from any
other origin receives `E_ANDROID_ORIGIN_DENIED` and is never dispatched.

## Handshake

Request:

```json
{ "id": 1, "port": "bridge", "op": "hello", "params": { "protocol": 1, "clientVersion": "0.1.0", "binarySupported": true, "maxFrameBytes": 65536 } }
```

Result:

```json
{
  "protocol": 1,
  "bridgeVersion": "0.1.0",
  "webviewVersion": "133.0.6943.137",
  "capabilities": ["bridge", "echo"],
  "binarySupported": true,
  "maxFrameBytes": 65536,
  "maxChunkBytes": 65536,
  "creditWindowBytes": 262144
}
```

`binarySupported` is true only when the provider advertises
`WEB_MESSAGE_ARRAY_BUFFER` **and** the client did not force base64. Base64 is a
first-class fallback, not an error path.

## Request/response envelopes

```json
{ "id": 2, "port": "tcp", "op": "open", "params": { "host": "example.com", "port": 443, "tls": true } }
{ "id": 2, "ok": true, "result": { "handle": "tcp-1" } }
{ "id": 3, "ok": false, "code": "E_ANDROID_DNS_FAILED", "message": "resolver rejected the query" }
```

An unsolicited event has no request id:

```json
{ "event": "data", "port": "tcp", "params": { "handle": "tcp-1", "seq": 0, "dataBase64": "AAEC" } }
{ "event": "close", "port": "tcp", "params": { "handle": "tcp-1", "code": "E_ANDROID_TCP_CLOSED" } }
{ "event": "error", "port": "bridge", "params": { "code": "E_ANDROID_BRIDGE_PROTOCOL", "message": "..." } }
```

## Stream chunks

Base64 mode: `{port, op:"chunk", params:{handle, seq, dataBase64}}`.

Binary mode: `SU` magic, version `1`, type `1`, a two-byte big-endian header
length, a UTF-8 JSON header, then payload bytes:

```text
53 55 01 01 <hi> <lo> {"id":2,"port":"tcp","handle":"tcp-1","seq":0} <payload>
```

The header is limited to 4 KiB. `maxFrameBytes` is the payload cap; an
oversized payload or control envelope is rejected with
`E_ANDROID_FRAME_TOO_LARGE`.

## Credits and backpressure

Each handle starts with a 256 KiB credit window and uses chunks no larger than
64 KiB. A JS writer may have multiple chunks in flight up to the window. Every
chunk acknowledgement returns a `credit` delta:

```json
{ "id": 2, "ok": true, "result": { "accepted": 65536, "credit": 65536 } }
```

At zero credit the writer waits. Native-to-JS data uses the same window in
reverse; the router queues bytes and flushes on:

```json
{ "port": "tcp", "op": "credit", "params": { "handle": "tcp-1", "bytes": 65536 } }
```

The page must attach its data handler before granting the first credit; native
does not read a TCP stream before the first grant. Credit is byte-based: one
65536 grant admits at most 65536 bytes, not 65536 chunks. An outbound queue that
exceeds its 4 MiB safety cap fails the stream instead of growing without bound.

## Cancel and close

```json
{ "id": 9, "port": "bridge", "op": "cancel", "params": { "target": 2 } }
{ "id": 10, "port": "bridge", "op": "close", "params": {} }
```

`bridge-js` sends `cancel` on timeout and on `AbortSignal`; a late response is
ignored. A closed bridge rejects pending work with
`E_ANDROID_BRIDGE_CLOSED`.

## Ports in the M1a client

`tcp` (`open`, `startTls`, `chunk`/write, `credit`, `close`), `dns`
(`lookup`), `http` (`fetch`), `keystore` (`get`, `set`, `delete`, `clear`),
`sqlite` (`open`, `exec`, `batch`, `close`), `lifecycle`
(`fgsStart`, `fgsStop`, `setFlagSecure`, `openExternal`), and
`plugin:<name>`.

M1a ships the JS clients, not the native port implementations. Native port
handlers arrive in M1b; until then a port call fails closed with
`E_ANDROID_CAPABILITY_DISABLED`.
