// SPDX-License-Identifier: MIT
// sure-apk command dispatcher. No product logic, no network access, and no
// secrets on argv.

import { copyFileSync, existsSync, mkdirSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";

import {
  assertNoSecretArgv,
  check16kAlignment,
  inspectApk,
  readStdinSecrets,
  signApk,
} from "./apk.js";
import { CAPABILITY_NOTES } from "./capabilities.js";
import { CliError, errorCode, errorMessage, fail } from "./errors.js";
import {
  buildAndroidFragment,
  mergeReleaseManifests,
  type ReleaseManifest,
} from "./manifest.js";
import { normalizeManifest, readManifest, type AbiFilter, type Capability, type SureApkManifest } from "./schema.js";
import { hydrateProject, validateAssets } from "./template.js";
import {
  assertMonotonic,
  deriveVersion,
  previousManifestPath,
  type DerivedVersion,
} from "./version.js";
import {
  fileSize,
  packageRoot,
  readJson,
  runTool,
  sha256File,
  writeJson,
  writeText,
} from "./util.js";

type FlagKind = "string" | "boolean";
type FlagSpec = Readonly<Record<string, FlagKind>>;

interface Parsed {
  readonly values: Readonly<Record<string, string | boolean>>;
  readonly positionals: readonly string[];
}

const USAGE = `sure-apk — generic Android packaging CLI (M1b)

usage:
  sure-apk init [--dir <path>] [--force] [--app-name <name>] [--app-id <id>]
  sure-apk build [--manifest <file>] [--out <dir>] [--work-dir <dir>]
                 [--runtime <dir>] [--template <dir>] [--previous <latest.json>]
                 [--check] [--dry-run] [--sign] [--force]
  sure-apk sign --apk <file> [--out <file>] [--manifest <file>]
                [--latest <file>] [--url <https-url> | --repo <owner/repo> --tag <vX.Y.Z>]
                [--version <semver>] [--asset-name <name>] [--stdin] [--no-latest]
  sure-apk manifest --apk <file> [--out <file>] [--manifest <file>]
                    [--url <https-url> | --repo <owner/repo> --tag <vX.Y.Z>]
                    [--version <semver>] [--asset-name <name>] [--allow-unsigned]
  sure-apk merge-manifest --out <file> [--allow-loopback] <fragment>...
  sure-apk verify [--manifest <file>] [--apk <file>] [--latest <file>]
                  [--previous <latest.json>] [--require <cap,cap>] [--check]
  sure-apk version [--manifest <file>] [--previous <latest.json>] [--check] [--json]
  sure-apk --help | --version

Secrets: keystore passwords/alias come from ANDROID_KEYSTORE_PASSWORD,
ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD and the keystore from
ANDROID_KEYSTORE_B64 or ANDROID_KEYSTORE_PATH, or from --stdin JSON. They are
never accepted on argv or printed.`;

function parseArgs(argv: readonly string[], spec: FlagSpec): Parsed {
  const values: Record<string, string | boolean> = {};
  const positionals: string[] = [];
  for (let index = 0; index < argv.length; index += 1) {
    const token = argv[index]!;
    if (!token.startsWith("--")) {
      positionals.push(token);
      continue;
    }
    const equals = token.indexOf("=");
    const name = equals === -1 ? token.slice(2) : token.slice(2, equals);
    const kind = spec[name];
    if (kind === undefined) fail("E_ANDROID_CLI_ARG", `unknown argument '--${name}'`);
    if (kind === "boolean") {
      if (equals !== -1) fail("E_ANDROID_CLI_ARG", `--${name} does not take a value`);
      values[name] = true;
      continue;
    }
    if (equals !== -1) {
      values[name] = token.slice(equals + 1);
      continue;
    }
    const value = argv[index + 1];
    if (value === undefined || value.startsWith("--")) {
      fail("E_ANDROID_CLI_ARG", `--${name} needs a value`);
    }
    values[name] = value;
    index += 1;
  }
  return { values, positionals };
}

function str(parsed: Parsed, name: string): string | undefined {
  const value = parsed.values[name];
  return typeof value === "string" ? value : undefined;
}

function bool(parsed: Parsed, name: string): boolean {
  return parsed.values[name] === true;
}

function text(value: string): void {
  console.log(value);
}

function loadManifest(path: string): { readonly manifest: SureApkManifest; readonly dir: string; readonly path: string } {
  const absolute = resolve(path);
  return { manifest: readManifest(absolute), dir: dirname(absolute), path: absolute };
}

function previousCode(
  manifestDir: string,
  explicit: string | undefined,
  useDefault: boolean,
): { code?: number; source?: string } {
  const path = previousManifestPath(manifestDir, explicit);
  if (explicit === undefined && !useDefault) return {};
  if (!existsSync(path)) return {};
  const value = readJson(path);
  if (value === null || typeof value !== "object" || Array.isArray(value)) {
    fail("E_ANDROID_MANIFEST_INVALID", `${path}: release manifest must be an object`);
  }
  const assets = (value as Record<string, unknown>)["assets"];
  const android = assets !== null && typeof assets === "object" && !Array.isArray(assets)
    ? (assets as Record<string, unknown>)["android-apk"]
    : undefined;
  if (android !== null && typeof android === "object" && !Array.isArray(android)) {
    const code = (android as Record<string, unknown>)["versionCode"];
    if (typeof code === "number" && Number.isSafeInteger(code)) return { code, source: path };
  }
  return { source: path };
}

function printDerived(manifest: SureApkManifest, derived: DerivedVersion): void {
  text(`app        ${manifest.appName} (${manifest.appId})`);
  text(`version    ${derived.versionName} (versionCode ${derived.versionCode})`);
  text(`sdk        min ${manifest.minSdk} · compile ${manifest.compileSdk} · target ${manifest.targetSdk}`);
  text(`abi        ${manifest.abiFilters.join(", ")}`);
  text(`assets     ${manifest.assetsDir} · ${manifest.requiredAssets.length} required file(s)`);
  text(`caps       ${manifest.capabilities.length === 0 ? "(base shell)" : manifest.capabilities.join(", ")}`);
}

async function commandInit(parsed: Parsed): Promise<number> {
  const base = resolve(str(parsed, "dir") ?? ".");
  const manifestPath = join(base, "sure-apk.json");
  if (existsSync(manifestPath) && !bool(parsed, "force")) {
    fail("E_ANDROID_CLI_ARG", `refusing to overwrite ${manifestPath} (use --force)`);
  }
  const manifest = {
    appName: str(parsed, "app-name") ?? "Example App",
    appId: str(parsed, "app-id") ?? "com.example.sureapp",
    versionSource: "package.json",
    versionCodeFormula: "semver-monotonic",
    assetsDir: "assets",
    requiredAssets: ["index.html"],
    minSdk: 29,
    compileSdk: 36,
    targetSdk: 36,
    abiFilters: ["arm64-v8a", "x86_64"],
    capabilities: ["keystore", "sqlite"],
    fgsType: null,
    flagSecure: "none",
    plugins: [],
  };
  normalizeManifest(manifest, manifestPath);
  writeJson(manifestPath, manifest);
  const packageJson = join(base, "package.json");
  if (!existsSync(packageJson)) {
    writeJson(packageJson, {
      "//": "SPDX-License-Identifier: MIT",
      name: "sure-apk-example",
      version: "0.1.0",
      private: true,
    });
  }
  const index = join(base, "assets", "index.html");
  if (!existsSync(index)) {
    writeText(
      index,
      "<!doctype html>\n<!-- SPDX-License-Identifier: MIT -->\n<html><head><meta charset=\"utf-8\"><title>Example App</title></head><body><p>sure-apk fixture</p></body></html>\n",
    );
  }
  text(`wrote ${manifestPath}`);
  text(`wrote ${index}`);
  text("next: sure-apk build --dry-run   (then sure-apk build)");
  return 0;
}

async function commandVersion(parsed: Parsed): Promise<number> {
  const loaded = loadManifest(str(parsed, "manifest") ?? "sure-apk.json");
  const derived = deriveVersion(loaded.manifest, loaded.dir);
  const previous = previousCode(loaded.dir, str(parsed, "previous") ?? str(parsed, "latest"), false);
  if (bool(parsed, "check") && previous.code !== undefined) {
    assertMonotonic(derived.versionCode, previous.code, previous.source ?? "previous manifest");
  }
  if (bool(parsed, "json")) {
    text(JSON.stringify({ versionName: derived.versionName, versionCode: derived.versionCode }, null, 2));
  } else {
    printDerived(loaded.manifest, derived);
  }
  return 0;
}

function assetCheck(manifest: SureApkManifest, manifestDir: string): void {
  validateAssets(manifest, manifestDir);
}

async function commandBuild(parsed: Parsed): Promise<number> {
  const loaded = loadManifest(str(parsed, "manifest") ?? "sure-apk.json");
  const derived = deriveVersion(loaded.manifest, loaded.dir);
  assetCheck(loaded.manifest, loaded.dir);

  const previous = previousCode(loaded.dir, str(parsed, "previous"), true);
  if (previous.code !== undefined) {
    assertMonotonic(derived.versionCode, previous.code, previous.source ?? "previous manifest");
  }

  if (bool(parsed, "check")) {
    printDerived(loaded.manifest, derived);
    text("check      manifest, assets, and version are valid");
    return 0;
  }

  const outDir = resolve(str(parsed, "out") ?? join(loaded.dir, "dist"));
  const workDir = resolve(str(parsed, "work-dir") ?? join(loaded.dir, ".sure-apk", "build"));
  const hydrated = hydrateProject({
    manifest: loaded.manifest,
    manifestDir: loaded.dir,
    workDir,
    version: derived,
    ...(str(parsed, "runtime") === undefined ? {} : { runtimeDir: str(parsed, "runtime")! }),
    ...(str(parsed, "template") === undefined ? {} : { templateDir: str(parsed, "template")! }),
    force: bool(parsed, "force"),
  });
  printDerived(loaded.manifest, derived);
  text(`work       ${hydrated.workDir}`);
  text(`permissions ${hydrated.plan.permissions.length === 0 ? "(none)" : hydrated.plan.permissions.join(", ")}`);

  if (bool(parsed, "dry-run")) {
    text(`plan       ${join(hydrated.workDir, "sure-apk-build-plan.json")}`);
    text("dry-run    template hydrated and assets copied; Gradle not invoked");
    return 0;
  }

  const gradlew = join(hydrated.workDir, process.platform === "win32" ? "gradlew.bat" : "gradlew");
  if (!existsSync(gradlew)) {
    fail("E_ANDROID_CLI_IO", `Gradle wrapper is missing from ${hydrated.workDir}`);
  }
  const gradle = runTool(gradlew, [":app:assembleRelease", "--no-daemon", "--stacktrace"], {
    cwd: hydrated.workDir,
    env: process.env,
  });
  if (gradle.status !== 0) {
    fail("E_ANDROID_VERIFY", `Gradle build failed: ${gradle.stderr.trim().split("\n").slice(-8).join("; ")}`);
  }
  const builtApk = hydrated.plan.apkPath;
  if (!existsSync(builtApk)) fail("E_ANDROID_VERIFY", `Gradle did not produce ${builtApk}`);
  const unsigned = join(outDir, `${loaded.manifest.appId}-${derived.versionName}-unsigned.apk`);
  copyBuilt(builtApk, unsigned);
  text(`apk        ${unsigned}`);

  if (bool(parsed, "sign")) {
    const signed = join(outDir, `${loaded.manifest.appId}-${derived.versionName}-signed.apk`);
    const result = signApk({ apk: unsigned, out: signed });
    text(`signed     ${result.apk}`);
    text(`signer     ${result.metadata.signerSha256 ?? "(unknown)"}`);
  }
  return 0;
}

function copyBuilt(source: string, target: string): void {
  mkdirSync(dirname(target), { recursive: true });
  copyFileSync(source, target);
}

async function commandSign(parsed: Parsed): Promise<number> {
  assertNoSecretArgv(process.argv.slice(2));
  const apk = str(parsed, "apk");
  if (apk === undefined) fail("E_ANDROID_CLI_ARG", "sign needs --apk <file>");
  const secrets = bool(parsed, "stdin") ? readStdinSecrets() : undefined;
  const result = signApk({
    apk,
    ...(str(parsed, "out") === undefined ? {} : { out: str(parsed, "out") }),
    ...(str(parsed, "keystore") === undefined ? {} : { keystore: str(parsed, "keystore") }),
    ...(secrets === undefined ? {} : { secrets }),
  });
  let manifest: SureApkManifest | undefined;
  if (str(parsed, "manifest") !== undefined) {
    const loaded = loadManifest(str(parsed, "manifest")!);
    const derived = deriveVersion(loaded.manifest, loaded.dir);
    checkApkAgainstManifest(result.metadata, loaded.manifest, derived);
    manifest = loaded.manifest;
  }
  const abi = resolveAbi(result.metadata.abi, manifest);

  text(`signed     ${result.apk}`);
  text(`version    ${result.metadata.versionName} (versionCode ${result.metadata.versionCode})`);
  text(`minSdk     ${result.metadata.minSdk}`);
  text(`abi        ${abi.join(", ")}`);
  text(`signer     ${result.metadata.signerSha256 ?? "(unknown)"}`);
  text(`sha256     ${sha256File(result.apk)}`);
  text(`size       ${fileSize(result.apk)} bytes`);

  if (!bool(parsed, "no-latest")) {
    const version = resolveVersion(parsed, result.metadata.versionName);
    const out = resolve(str(parsed, "latest") ?? join("dist", "latest.json"));
    const fragment = buildAndroidFragment({
      sha256: sha256File(result.apk),
      size: fileSize(result.apk),
      versionCode: result.metadata.versionCode,
      versionName: result.metadata.versionName,
      minSdk: result.metadata.minSdk,
      targetSdk: result.metadata.targetSdk,
      abi,
      signerSha256: result.metadata.signerSha256,
      version,
      ...(str(parsed, "released") === undefined ? {} : { released: str(parsed, "released") }),
      ...(str(parsed, "tag") === undefined ? {} : { tag: str(parsed, "tag") }),
      ...(str(parsed, "repo") === undefined ? {} : { repo: str(parsed, "repo") }),
      ...(str(parsed, "url") === undefined ? {} : { url: str(parsed, "url") }),
      ...(str(parsed, "asset-name") === undefined ? {} : { assetName: str(parsed, "asset-name") }),
      out,
      allowLoopback: bool(parsed, "allow-loopback"),
    });
    text(`manifest   ${out} (${Object.keys(fragment.assets).join(", ")})`);
  }
  return 0;
}

function resolveVersion(parsed: Parsed, fallback: string): string {
  const explicit = str(parsed, "version");
  if (explicit !== undefined) return explicit;
  if (str(parsed, "manifest") !== undefined) {
    const loaded = loadManifest(str(parsed, "manifest")!);
    return deriveVersion(loaded.manifest, loaded.dir).versionName;
  }
  return fallback;
}

function resolveAbi(metadataAbi: readonly string[], manifest: SureApkManifest | undefined): readonly string[] {
  if (metadataAbi.length > 0) return metadataAbi;
  if (manifest !== undefined) return manifest.abiFilters;
  return fail(
    "E_ANDROID_VERIFY",
    "APK has no native libraries; pass --manifest so abiFilters can be recorded",
  );
}

function checkApkAgainstManifest(metadata: {
  versionCode: number;
  versionName: string;
  minSdk: number;
  targetSdk: number;
}, manifest: SureApkManifest, derived: DerivedVersion): void {
  if (metadata.versionCode !== derived.versionCode) {
    fail("E_ANDROID_VERIFY", `APK versionCode ${metadata.versionCode} does not match derived ${derived.versionCode}`);
  }
  if (metadata.versionName !== derived.versionName) {
    fail("E_ANDROID_VERIFY", `APK versionName '${metadata.versionName}' does not match derived '${derived.versionName}'`);
  }
  if (metadata.minSdk !== manifest.minSdk) {
    fail("E_ANDROID_VERIFY", `APK minSdk ${metadata.minSdk} does not match manifest ${manifest.minSdk}`);
  }
  if (metadata.targetSdk !== manifest.targetSdk) {
    fail("E_ANDROID_VERIFY", `APK targetSdk ${metadata.targetSdk} does not match manifest ${manifest.targetSdk}`);
  }
}

async function commandManifest(parsed: Parsed): Promise<number> {
  const apk = str(parsed, "apk");
  if (apk === undefined) fail("E_ANDROID_CLI_ARG", "manifest needs --apk <file>");
  const metadata = inspectApk(apk, { allowUnsigned: bool(parsed, "allow-unsigned") });
  let version = resolveVersion(parsed, metadata.versionName);
  let manifestDir = resolve(".");
  let manifest: SureApkManifest | undefined;
  if (str(parsed, "manifest") !== undefined) {
    const loaded = loadManifest(str(parsed, "manifest")!);
    manifestDir = loaded.dir;
    manifest = loaded.manifest;
    const derived = deriveVersion(loaded.manifest, loaded.dir);
    version = str(parsed, "version") ?? derived.versionName;
    checkApkAgainstManifest(metadata, loaded.manifest, derived);
  }
  const abi = resolveAbi(metadata.abi, manifest);
  const out = resolve(str(parsed, "out") ?? join(manifestDir, "dist", "latest.json"));
  const fragment = buildAndroidFragment({
    sha256: sha256File(apk),
    size: fileSize(apk),
    versionCode: metadata.versionCode,
    versionName: metadata.versionName,
    minSdk: metadata.minSdk,
    targetSdk: metadata.targetSdk,
    abi,
    signerSha256: metadata.signerSha256,
    version,
    ...(str(parsed, "released") === undefined ? {} : { released: str(parsed, "released") }),
    ...(str(parsed, "tag") === undefined ? {} : { tag: str(parsed, "tag") }),
    ...(str(parsed, "repo") === undefined ? {} : { repo: str(parsed, "repo") }),
    ...(str(parsed, "url") === undefined ? {} : { url: str(parsed, "url") }),
    ...(str(parsed, "asset-name") === undefined ? {} : { assetName: str(parsed, "asset-name") }),
    out,
    allowLoopback: bool(parsed, "allow-loopback"),
  });
  text(`manifest   ${out} (${Object.keys(fragment.assets).join(", ")})`);
  text(`sha256     ${sha256File(apk)}`);
  text(`signer     ${metadata.signerSha256 ?? "(unsigned)"}`);
  return 0;
}

async function commandMerge(parsed: Parsed): Promise<number> {
  const out = str(parsed, "out");
  if (out === undefined) fail("E_ANDROID_CLI_ARG", "merge-manifest needs --out <file>");
  if (parsed.positionals.length === 0) fail("E_ANDROID_CLI_ARG", "merge-manifest needs at least one fragment");
  const fragments = parsed.positionals.map((file) => {
    const value = readJson(resolve(file));
    if (value === null || typeof value !== "object" || Array.isArray(value)) {
      fail("E_ANDROID_MANIFEST_INVALID", `${file}: fragment must be a JSON object`);
    }
    return value as ReleaseManifest;
  });
  const merged = mergeReleaseManifests(fragments, { allowLoopback: bool(parsed, "allow-loopback") });
  writeJson(resolve(out), merged);
  text(`manifest   ${resolve(out)} (${Object.keys(merged.assets).join(", ")})`);
  return 0;
}

async function commandVerify(parsed: Parsed): Promise<number> {
  const loaded = loadManifest(str(parsed, "manifest") ?? "sure-apk.json");
  const derived = deriveVersion(loaded.manifest, loaded.dir);
  assetCheck(loaded.manifest, loaded.dir);
  text(`manifest   ${loaded.path} valid`);

  const previous = previousCode(loaded.dir, str(parsed, "previous"), false);
  if (previous.code !== undefined) {
    assertMonotonic(derived.versionCode, previous.code, previous.source ?? "previous manifest");
    text(`monotonic  ${derived.versionCode} > ${previous.code}`);
  }

  const required = (str(parsed, "require") ?? "").split(",").map((item) => item.trim()).filter((item) => item.length > 0);
  for (const capability of required) {
    if (!loaded.manifest.capabilities.includes(capability as Capability)) {
      fail("E_ANDROID_VERIFY", `required capability '${capability}' is not declared in the manifest`);
    }
  }
  if (required.length > 0) text(`capabilities ${required.join(", ")} declared`);

  const latestPath = str(parsed, "latest");
  let latest: Record<string, unknown> | undefined;
  if (latestPath !== undefined) {
    if (!existsSync(resolve(latestPath))) fail("E_ANDROID_VERIFY", `latest manifest not found: ${latestPath}`);
    const value = readJson(resolve(latestPath));
    if (value === null || typeof value !== "object" || Array.isArray(value)) {
      fail("E_ANDROID_VERIFY", `${latestPath}: release manifest must be an object`);
    }
    latest = value as Record<string, unknown>;
    const assets = latest["assets"];
    const android = assets !== null && typeof assets === "object" && !Array.isArray(assets)
      ? (assets as Record<string, unknown>)["android-apk"]
      : undefined;
    if (android === null || typeof android !== "object" || Array.isArray(android)) {
      fail("E_ANDROID_VERIFY", `${latestPath}: no android-apk asset`);
    }
    const code = (android as Record<string, unknown>)["versionCode"];
    if (code !== derived.versionCode) {
      fail("E_ANDROID_VERIFY", `latest versionCode ${String(code)} does not match derived ${derived.versionCode}`);
    }
    text(`latest     ${latestPath} matches versionCode ${derived.versionCode}`);
  }

  const apk = str(parsed, "apk");
  if (apk !== undefined) {
    const metadata = inspectApk(apk);
    if (!metadata.v2 && !metadata.v3) fail("E_ANDROID_VERIFY", "APK is not signed with v2 or v3");
    if (metadata.versionCode !== derived.versionCode) {
      fail("E_ANDROID_VERIFY", `APK versionCode ${metadata.versionCode} does not match derived ${derived.versionCode}`);
    }
    if (metadata.minSdk !== loaded.manifest.minSdk) {
      fail("E_ANDROID_VERIFY", `APK minSdk ${metadata.minSdk} does not match manifest ${loaded.manifest.minSdk}`);
    }
    if (metadata.targetSdk !== loaded.manifest.targetSdk) {
      fail("E_ANDROID_VERIFY", `APK targetSdk ${metadata.targetSdk} does not match manifest ${loaded.manifest.targetSdk}`);
    }
    for (const abi of metadata.abi) {
      if (!loaded.manifest.abiFilters.includes(abi as AbiFilter)) {
        fail("E_ANDROID_VERIFY", `APK ABI ${abi} is not in abiFilters`);
      }
    }
    if (latest !== undefined) {
      const assets = latest["assets"] as Record<string, unknown>;
      const android = assets["android-apk"] as Record<string, unknown>;
      if (android["sha256"] !== sha256File(apk)) fail("E_ANDROID_VERIFY", "APK sha256 does not match latest.json");
      if (android["signerSha256"] !== metadata.signerSha256) {
        fail("E_ANDROID_VERIFY", "APK signerSha256 does not match latest.json");
      }
      text("latest     sha256 and signer match");
    }
    check16kAlignment(apk);
    text(`apk        ${basename(apk)} verified (${metadata.signerSha256 ?? "unsigned"})`);
  }
  return 0;
}

function commandHelp(): number {
  text(USAGE);
  return 0;
}

function commandCliVersion(): number {
  const pkg = readJson(join(packageRoot(), "package.json"));
  const version = pkg !== null && typeof pkg === "object" && !Array.isArray(pkg)
    ? (pkg as Record<string, unknown>)["version"]
    : undefined;
  text(typeof version === "string" ? version : "0.0.0-unknown");
  return 0;
}

/** Run the CLI and return an exit code. Never calls process.exit. */
export async function runCli(argv: readonly string[]): Promise<number> {
  try {
    if (argv.length === 0 || argv[0] === "--help" || argv[0] === "-h" || argv[0] === "help") return commandHelp();
    if (argv[0] === "--version") return commandCliVersion();
    const [command, ...rest] = argv;
    switch (command) {
      case "init":
        return await commandInit(parseArgs(rest, { dir: "string", force: "boolean", "app-name": "string", "app-id": "string" }));
      case "build":
        return await commandBuild(parseArgs(rest, {
          manifest: "string", out: "string", "work-dir": "string", runtime: "string", template: "string",
          previous: "string", check: "boolean", "dry-run": "boolean", sign: "boolean", force: "boolean",
        }));
      case "sign":
        assertNoSecretArgv(argv);
        return await commandSign(parseArgs(rest, {
          apk: "string", out: "string", manifest: "string", latest: "string", url: "string", repo: "string",
          tag: "string", version: "string", "asset-name": "string", released: "string", stdin: "boolean",
          "no-latest": "boolean", "allow-loopback": "boolean", keystore: "string",
        }));
      case "manifest":
        return await commandManifest(parseArgs(rest, {
          apk: "string", out: "string", manifest: "string", url: "string", repo: "string", tag: "string",
          version: "string", "asset-name": "string", released: "string", "allow-unsigned": "boolean",
          "allow-loopback": "boolean",
        }));
      case "merge-manifest":
        return await commandMerge(parseArgs(rest, { out: "string", "allow-loopback": "boolean" }));
      case "verify":
        return await commandVerify(parseArgs(rest, {
          manifest: "string", apk: "string", latest: "string", previous: "string", require: "string", check: "boolean",
        }));
      case "version":
        return await commandVersion(parseArgs(rest, {
          manifest: "string", previous: "string", latest: "string", check: "boolean", json: "boolean",
        }));
      default:
        fail("E_ANDROID_CLI_ARG", `unknown command '${command}' (try --help)`);
    }
  } catch (error) {
    if (error instanceof CliError) {
      console.error(error.message);
      return 1;
    }
    console.error(`${errorCode(error, "E_ANDROID_CLI_IO")}: ${errorMessage(error)}`);
    return 1;
  }
}

export const HELP_TEXT = USAGE;

export { CAPABILITY_NOTES };
