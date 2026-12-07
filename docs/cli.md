<!-- SPDX-License-Identifier: MIT -->
# `sure-apk` CLI

`sure-apk` is the zero-runtime-dependency Node 22 ESM packaging CLI. It is
product-neutral: the consumer supplies app identity, built assets, SDK levels,
ABI filters, and a least-privilege capability set.

## Install and help

The workspace package is `packages/cli` (`@shing.wong/sure-apk`, binary
`sure-apk`). This branch does **not** publish it to npm.

```bash
npm install
npm run build
npx sure-apk --help
```

## Commands

| Command | Purpose |
| --- | --- |
| `init` | Write a minimal valid `sure-apk.json`, `package.json` (if absent), and `assets/index.html`. |
| `build` | Validate, derive version, hydrate the Gradle template, copy assets, map capabilities, invoke Gradle, and optionally sign. |
| `sign` | Sign with `apksigner` (v2/v3), verify, and write SHA-256/size/versionCode/minSdk/ABI/signer to `latest.json`. Secrets via env/stdin only. |
| `manifest` | Describe an existing APK as a shared-shape `latest.json` fragment. |
| `merge-manifest` | Merge desktop and Android fragments; rejects version drift and duplicate asset keys. |
| `verify` | Schema, assets, version monotonicity, APK signature/hash, SDK/ABI, required capabilities. |
| `version` | Print the single-source versionName and derived versionCode; `--check` enforces monotonicity against a previous manifest. |

### `init`

```bash
sure-apk init [--dir <path>] [--force] [--app-name <name>] [--app-id <id>]
```

The generated manifest is validated before it is written.

### `build`

```bash
sure-apk build [--manifest sure-apk.json] [--out dist] [--work-dir .sure-apk/build]
               [--runtime <packages/android-runtime>] [--template <template>]
               [--previous latest.json] [--check] [--dry-run] [--sign] [--force]
```

- `--check` validates the manifest, required assets, and versionCode without
  writing a work directory or invoking Gradle.
- `--dry-run` hydrates the template, copies assets, and writes
  `sure-apk-build-plan.json`, but does not invoke Gradle.
- `--sign` signs the produced release APK using the env/stdin secrets below.
- Without `--sign`, Gradle's unsigned release APK is copied to `dist/`.
- The hydrated work directory is marked `.sure-apk-generated`; the CLI refuses
  to overwrite an unmarked directory unless `--force` is given.

The template is pinned to Gradle 8.11.1 (SHA-256 in the wrapper properties),
Android Gradle Plugin 8.10.1, Kotlin 2.1.21, and JDK 17. It consumes
`packages/android-runtime` as a Gradle project and applies the consumer's
`compileSdk`/`targetSdk`/`minSdk`/`versionCode`/`versionName`/`abiFilters`.

The generated `MainActivity` extends `SureWebViewActivity` and calls
`GenericPorts.handlers(this, setOf(...))` with exactly the manifest's
capabilities, so enabling a capability both hydrates its permissions and
registers its bridge handler. A consumer that needs explicit STARTTLS ports or
product plugins overrides `bridgeHandlers()`.

### `sign`

```bash
sure-apk sign --apk <file> [--out <file>] [--manifest sure-apk.json]
              [--latest dist/latest.json]
              [--url <https-url> | --repo <owner/repo> --tag <vX.Y.Z>]
              [--version <semver>] [--asset-name <name>] [--stdin] [--no-latest]
```

Secrets are read from:

| Secret | Environment variable | stdin JSON key |
| --- | --- | --- |
| Keystore (base64) | `ANDROID_KEYSTORE_B64` | `keystoreB64` |
| Keystore path (alternative) | `ANDROID_KEYSTORE_PATH` | `keystorePath` |
| Keystore password | `ANDROID_KEYSTORE_PASSWORD` | `keystorePassword` |
| Key alias | `ANDROID_KEY_ALIAS` | `keyAlias` |
| Key password | `ANDROID_KEY_PASSWORD` | `keyPassword` |

`--stdin` reads one JSON object from stdin. Passwords never appear on argv; the
CLI rejects `--password`, `--storepass`, `--key-pass`, and `--ks-pass` and passes
`apksigner` the environment-variable *names* (`env:SURE_APK_STORE_PASS`,
`env:SURE_APK_KEY_PASS`). A base64 keystore is decoded to a mode-`0600` temporary
file and removed after signing. `apksigner verify --verbose --print-certs` must
succeed and report v2 or v3 before metadata is written.

### `manifest` and `merge-manifest`

```bash
sure-apk manifest --apk <file> --manifest sure-apk.json \
  --out dist/latest.json --repo <owner/repo> --tag v0.3.0

sure-apk merge-manifest --out dist/latest.json dist/latest-*.json
```

`latest.json` keeps the shared shape:

```json
{
  "version": "0.3.0",
  "released": "2026-12-06T00:00:00.000Z",
  "assets": {
    "android-apk": {
      "url": "https://github.com/owner/repo/releases/download/v0.3.0/app.apk",
      "sha256": "<64 lowercase hex>",
      "size": 5481666,
      "build": "3e8",
      "builtAt": "2026-12-06T00:00:00.000Z",
      "versionCode": 1000,
      "versionName": "0.1.0",
      "minSdk": 29,
      "targetSdk": 36,
      "abi": ["arm64-v8a", "x86_64"],
      "signerSha256": "<64 lowercase hex or null>"
    }
  }
}
```

Desktop `install.sh` selects `linux-x64`/`darwin-*`; `install.ps1` indexes
`win32-x64`. They never iterate unknown keys, so `android-apk` is inert for
desktop. The adapter intentionally mirrors the
`@shing.wong/sure-wasm-helper/manifest` shape rather than adding a runtime
dependency.

### `verify`

```bash
sure-apk verify [--manifest sure-apk.json] [--apk dist/app-signed.apk]
                [--latest dist/latest.json] [--previous old-latest.json]
                [--require keystore,sqlite] [--check]
```

Checks: schema; required assets; derived versionCode; optional monotonicity
against `--previous`; candidate `latest.json` versionCode; `apksigner` v2/v3;
APK versionCode/versionName/minSdk/targetSdk/ABI; SHA-256 and signer match with
`latest.json`; and a 16 KB zipalign check when `zipalign` is available.

### `version`

```bash
sure-apk version [--manifest sure-apk.json] [--previous latest.json] [--check] [--json]
```

`versionSource` is a relative JSON path (typically `package.json`) with a semver
`version` field. `versionCodeFormula: "semver-monotonic"` maps
`MAJOR.MINOR.PATCH` to `MAJOR*1000000 + MINOR*1000 + PATCH`.
`--check` fails unless the derived code is strictly greater than the previous
manifest's code.

## Manifest

The canonical contract is `schema/sure-apk.schema.json`; the CLI ships a
byte-identical mirror under `packages/cli/schema/`. Required fields:
`appName`, `appId`, `versionSource`, `versionCodeFormula`, `assetsDir`,
`requiredAssets`, `minSdk`, `compileSdk`, `targetSdk`, `abiFilters`,
`capabilities`. Optional: `icon`, `fgsType`, `flagSecure`, `updateUrl`,
`plugins`.

| Capability | Permissions | Components |
| --- | --- | --- |
| *(base)* | none | hardened activity from the runtime |
| `keystore` | none | none |
| `sqlite` | none | none |
| `tcp-tls` | `INTERNET`, `ACCESS_NETWORK_STATE` | none |
| `dns` | `INTERNET`, `ACCESS_NETWORK_STATE` | none |
| `http` | `INTERNET`, `ACCESS_NETWORK_STATE` | none |
| `foreground-service` | `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS` | `ForegroundKeeperService` (`specialUse`) |
| `updater` | `INTERNET`, `ACCESS_NETWORK_STATE`, `REQUEST_INSTALL_PACKAGES` | `FileProvider` |

`fgsType` must be `"specialUse"` exactly when `foreground-service` is declared,
and `null` otherwise. `flagSecure` is emitted as a boolean app resource for the
consumer; the runtime does not silently force it.

## Error codes

Manifest/schema failures use `E_ANDROID_MANIFEST_INVALID` with JSON-pointer
detail. This branch adds CLI-local codes that the bridge/ports owner should add
to `docs/errors.md`:

- `E_ANDROID_CLI_ARG` — unknown argument, missing value, or secret on argv.
- `E_ANDROID_CLI_IO` — filesystem/tool invocation failure.
- `E_ANDROID_SIGNING` — missing/invalid signing material or `apksigner` failure.
- `E_ANDROID_VERIFY` — APK/signature/hash/version/SDK/ABI verification failure.

## Release status

`.github/workflows/release.yml` is scaffolding only:

- it triggers on `v*` tags (never branch pushes) and re-checks
  `GITHUB_REF_TYPE=tag`;
- it uses the protected `release` environment;
- it references `ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` by name only;
- it builds, signs, runs `apksigner verify`, writes `SHA256SUMS`, writes
  `latest.json`, copies `NOTICE.md`, and uploads staging artifacts;
- it refuses to run unless the owner sets
  `SURE_ANDROID_RELEASE_ENABLED=true` after physical-arm64 performance evidence
  and owner signing secrets are available.

No npm publish, tag creation, real keystore, or published APK is part of this
branch.
