<!-- SPDX-License-Identifier: MIT -->
# Compatibility

Measured by M0 on 2026-12-06. This page is the compact support contract; the
full measurements, commands, and raw evidence live in
[`phase0-android-spike.md`](phase0-android-spike.md) and
`spike/evidence/` on the throwaway `spike/android-m0` branch.

## Support floor

| Item | Value |
| --- | --- |
| `minSdk` | **29** (M0 applied the documented fallback from API 26) |
| `compileSdk` / `targetSdk` | **36 / 36** |
| Release ABI | **`arm64-v8a`** |
| Dev/emulator ABI | **`x86_64`** |
| Excluded ABI | `armeabi-v7a` |
| 16 KB page alignment | Required for every bundled `.so`; verified with `zipalign -c -P 16 -v 4` |
| Storage backend | **`androidx.sqlite:sqlite-bundled`** (SQLite 3.50.1) |
| WebView floor | `WEB_MESSAGE_LISTENER` + base64 bridge, or fail closed with `E_ANDROID_WEBVIEW_UNSUPPORTED` |

`minSdk 29` alone is not a WebView guarantee. The runtime must still check the
provider version/features and show the unsupported-WebView screen instead of
partially booting.

## Measured WebView matrix

All rows are stock system images, not Play-updated providers.

| API | WebView provider | `WEB_MESSAGE_LISTENER` | `WEB_MESSAGE_ARRAY_BUFFER` | DOM storage | Module workers | OPFS | `SharedArrayBuffer` / `crossOriginIsolated` | SAH pool |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 26 | `com.android.chrome` 69.0.3497.100 | **no** | **no** | yes | **no** | **no** | **no / no** | **no** |
| 30 | `com.google.android.webview` 83.0.4103.106 | yes | **no** | yes | yes | **no** | **no / no** | **no** |
| 33 | `com.google.android.webview` 109.0.5414.123 | yes | **no** | yes | yes | yes | **no / no** | **no** |
| 36 | `com.google.android.webview` 133.0.6943.137 | yes | yes | yes | yes | yes | **no / no** | **no** |

Consequences:

1. **Binary bridge is negotiated, never assumed.** WebView 83 and 109 support
   `WEB_MESSAGE_LISTENER` but not `WEB_MESSAGE_ARRAY_BUFFER`; `bridge-js` falls
   back to base64 transparently.
2. **OPFS + `sqlite3.wasm` is NO-GO.** Android WebView delivered the COOP/COEP
   headers but kept `crossOriginIsolated = false` and did not expose
   `SharedArrayBuffer` on any tested provider. The bundled SQLite backend is
   therefore locked.
3. **API 26 is unsupported.** Stock Chrome 69 lacks the listener, module
   workers, and OPFS. Do not ship API 26 support on that provider.

## Per-API notes

- **API 26:** research-only. Do not advertise support.
- **API 30:** functional baseline for the base64 bridge and bundled SQLite.
  Binary messages are unavailable.
- **API 33:** OPFS exists but is not used. Binary messages are unavailable.
- **API 36:** full baseline: binary + base64 bridge, bundled SQLite, FTS5,
  `RETURNING`, JSON1, 16 KB alignment.

## Open items

| Item | Status | Reason |
| --- | --- | --- |
| Physical-arm64 throughput/latency and 10k-message workload | **OPEN** | No physical device attached; emulator numbers are not accepted |
| Bridge p95 <= 50 ms | **OPEN** | Same |
| Play-updated WebView providers on API 29/30/33 devices | **OPEN** | Only stock images were measured |
| Real public MX/SRV discovery | **OPEN** | Only a neutral local resolver was tested |
| User-confirmed `PackageInstaller` update/rollback UI | **MANUAL** | Headless `adb`/`pm` checks only |
