// SPDX-License-Identifier: MIT
// APK inspection and signing. Keystore material and passwords come only from
// the environment or stdin; the signing child receives them through named
// environment variables, never through argv.

import { readFileSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";

import { fail } from "./errors.js";
import type { AndroidApkAsset } from "./manifest.js";
import { sha256File, fileSize, findAndroidTool, makeTempDir, removeTree, runTool, writeSecretFile } from "./util.js";

export interface ApkMetadata {
  readonly versionCode: number;
  readonly versionName: string;
  readonly minSdk: number;
  readonly targetSdk: number;
  readonly abi: readonly string[];
  readonly signerSha256: string | null;
  readonly v2: boolean;
  readonly v3: boolean;
}

export interface InspectOptions {
  readonly allowUnsigned?: boolean;
  readonly apksigner?: string;
  readonly aapt2?: string;
}

export interface SignOptions {
  readonly apk: string;
  readonly out?: string;
  readonly keystore?: string;
  readonly env?: NodeJS.ProcessEnv;
  readonly secrets?: StdinSecrets;
}

export interface StdinSecrets {
  readonly keystoreB64?: string;
  readonly keystorePath?: string;
  readonly keystorePassword?: string;
  readonly keyAlias?: string;
  readonly keyPassword?: string;
}

const SECRET_ARGS = /^--(?:storepass|keypass|ks-pass|key-pass|password|keystore-password|key-password)(?:=|$)/i;

export function assertNoSecretArgv(argv: readonly string[]): void {
  for (const arg of argv) {
    if (SECRET_ARGS.test(arg)) {
      fail("E_ANDROID_CLI_ARG", `secrets must not appear on argv ('${arg.split("=")[0]}'); use env or stdin`);
    }
  }
}

function parseField(output: string, pattern: RegExp, field: string): string {
  const match = pattern.exec(output);
  if (match === null || match[1] === undefined) {
    fail("E_ANDROID_VERIFY", `APK inspection did not report ${field}`);
  }
  return match[1];
}

function aaptBadging(apk: string, aapt2?: string): string {
  const tool = aapt2 ?? findAndroidTool("aapt2");
  if (tool === undefined) return fail("E_ANDROID_VERIFY", "aapt2 not found; set ANDROID_HOME or SURE_APK_AAPT2");
  const result = runTool(tool, ["dump", "badging", apk]);
  if (result.status !== 0) {
    fail("E_ANDROID_VERIFY", `aapt2 could not read ${basename(apk)}: ${result.stderr.trim()}`);
  }
  return result.stdout;
}

export function inspectApk(apk: string, options: InspectOptions = {}): ApkMetadata {
  const absolute = resolve(apk);
  const badging = aaptBadging(absolute, options.aapt2);
  const versionCode = Number(parseField(badging, /versionCode='(\d+)'/, "versionCode"));
  const versionName = parseField(badging, /versionName='([^']*)'/, "versionName");
  const minSdk = Number(parseField(badging, /(?:minSdkVersion|sdkVersion):'(\d+)'/, "sdkVersion"));
  const targetSdk = Number(parseField(badging, /targetSdkVersion:'(\d+)'/, "targetSdkVersion"));
  const nativeLine = /^native-code: (.*)$/m.exec(badging);
  const abi =
    nativeLine === null
      ? []
      : [...nativeLine[1]!.matchAll(/'([^']+)'/g)].map((match) => match[1]!).filter((value) => value.length > 0);

  const apksigner = options.apksigner ?? findAndroidTool("apksigner");
  if (apksigner === undefined) {
    if (options.allowUnsigned === true) {
      return { versionCode, versionName, minSdk, targetSdk, abi, signerSha256: null, v2: false, v3: false };
    }
    return fail("E_ANDROID_VERIFY", "apksigner not found; set ANDROID_HOME or SURE_APK_APKSIGNER");
  }
  const verified = runTool(apksigner, ["verify", "--verbose", "--print-certs", absolute]);
  if (verified.status !== 0) {
    if (options.allowUnsigned === true) {
      return { versionCode, versionName, minSdk, targetSdk, abi, signerSha256: null, v2: false, v3: false };
    }
    fail("E_ANDROID_VERIFY", `apksigner verify failed for ${basename(apk)}: ${verified.stderr.trim()}`);
  }
  const output = `${verified.stdout}\n${verified.stderr}`;
  const signerMatch = /Signer #1 certificate SHA-256 digest:\s*([0-9a-f]{64})/i.exec(output);
  const v2 = /Verified using v2 scheme \(APK Signature Scheme v2\):\s*true/i.test(output);
  const v3 = /Verified using v3 scheme \(APK Signature Scheme v3\):\s*true/i.test(output);
  const signerSha256 = signerMatch?.[1]?.toLowerCase() ?? null;
  if (signerSha256 === null && options.allowUnsigned !== true) {
    fail("E_ANDROID_VERIFY", "apksigner verify did not report a signer certificate");
  }
  return { versionCode, versionName, minSdk, targetSdk, abi, signerSha256, v2, v3 };
}

export function check16kAlignment(apk: string): void {
  const zipalign = findAndroidTool("zipalign");
  if (zipalign === undefined) return;
  const result = runTool(zipalign, ["-c", "-P", "16", "-v", "4", resolve(apk)]);
  if (result.status !== 0) {
    fail("E_ANDROID_VERIFY", `zipalign 16 KB alignment check failed: ${result.stderr.trim() || result.stdout.trim()}`);
  }
}

export function readStdinSecrets(): StdinSecrets {
  let text: string;
  try {
    text = readFileSync(0, "utf8");
  } catch (error) {
    return fail("E_ANDROID_CLI_IO", `cannot read stdin: ${(error as Error).message}`);
  }
  if (text.trim().length === 0) return {};
  let parsed: unknown;
  try {
    parsed = JSON.parse(text) as unknown;
  } catch (error) {
    return fail("E_ANDROID_CLI_ARG", `stdin secrets must be JSON: ${(error as Error).message}`);
  }
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
    fail("E_ANDROID_CLI_ARG", "stdin secrets must be a JSON object");
  }
  const record = parsed as Record<string, unknown>;
  const pick = (key: string): string | undefined => {
    const value = record[key];
    return typeof value === "string" && value.length > 0 ? value : undefined;
  };
  return {
    ...(pick("keystoreB64") === undefined ? {} : { keystoreB64: pick("keystoreB64") }),
    ...(pick("keystorePath") === undefined ? {} : { keystorePath: pick("keystorePath") }),
    ...(pick("keystorePassword") === undefined ? {} : { keystorePassword: pick("keystorePassword") }),
    ...(pick("keyAlias") === undefined ? {} : { keyAlias: pick("keyAlias") }),
    ...(pick("keyPassword") === undefined ? {} : { keyPassword: pick("keyPassword") }),
  };
}

interface ResolvedKeystore {
  readonly path: string;
  readonly password: string;
  readonly alias: string;
  readonly keyPassword: string;
  readonly cleanup: () => void;
}

function resolveKeystore(options: SignOptions): ResolvedKeystore {
  const env = options.env ?? process.env;
  const secrets = options.secrets ?? {};
  const b64 = secrets.keystoreB64 ?? env["ANDROID_KEYSTORE_B64"];
  const configuredPath = secrets.keystorePath ?? options.keystore ?? env["ANDROID_KEYSTORE_PATH"];
  const password = secrets.keystorePassword ?? env["ANDROID_KEYSTORE_PASSWORD"];
  const alias = secrets.keyAlias ?? env["ANDROID_KEY_ALIAS"];
  const keyPassword = secrets.keyPassword ?? env["ANDROID_KEY_PASSWORD"] ?? password;

  if (password === undefined || password.length === 0) {
    fail("E_ANDROID_SIGNING", "ANDROID_KEYSTORE_PASSWORD (or stdin keystorePassword) is required");
  }
  if (alias === undefined || alias.length === 0) {
    fail("E_ANDROID_SIGNING", "ANDROID_KEY_ALIAS (or stdin keyAlias) is required");
  }
  if (keyPassword === undefined || keyPassword.length === 0) {
    fail("E_ANDROID_SIGNING", "ANDROID_KEY_PASSWORD (or stdin keyPassword) is required");
  }

  if (b64 !== undefined && b64.length > 0) {
    const directory = makeTempDir("sure-apk-keystore-");
    const path = join(directory, "release.jks");
    let bytes: Buffer;
    try {
      bytes = Buffer.from(b64, "base64");
    } catch {
      removeTree(directory);
      return fail("E_ANDROID_SIGNING", "ANDROID_KEYSTORE_B64 is not valid base64");
    }
    if (bytes.length === 0) {
      removeTree(directory);
      fail("E_ANDROID_SIGNING", "ANDROID_KEYSTORE_B64 decoded to an empty file");
    }
    writeSecretFile(path, bytes);
    return { path, password, alias, keyPassword, cleanup: () => removeTree(directory) };
  }

  if (configuredPath === undefined || configuredPath.length === 0) {
    fail("E_ANDROID_SIGNING", "set ANDROID_KEYSTORE_B64 or ANDROID_KEYSTORE_PATH (or pass --keystore)");
  }
  const absolute = resolve(configuredPath);
  try {
    // Existence is checked by the signing tool; reading here gives a clear error
    // without exposing the path contents.
    fileSize(absolute);
  } catch {
    fail("E_ANDROID_SIGNING", `keystore file does not exist: ${absolute}`);
  }
  return { path: absolute, password, alias, keyPassword, cleanup: () => undefined };
}

export function signApk(options: SignOptions): { readonly apk: string; readonly metadata: ApkMetadata } {
  const apksigner = findAndroidTool("apksigner");
  if (apksigner === undefined) {
    fail("E_ANDROID_SIGNING", "apksigner not found; set ANDROID_HOME or SURE_APK_APKSIGNER");
  }
  const source = resolve(options.apk);
  const target = resolve(options.out ?? join(dirname(source), `${basename(source).replace(/\.apk$/i, "")}-signed.apk`));
  const keystore = resolveKeystore(options);
  const env = { ...(options.env ?? process.env) };
  env["SURE_APK_STORE_PASS"] = keystore.password;
  env["SURE_APK_KEY_PASS"] = keystore.keyPassword;
  try {
    const result = runTool(
      apksigner,
      [
        "sign",
        "--ks",
        keystore.path,
        "--ks-key-alias",
        keystore.alias,
        "--ks-pass",
        "env:SURE_APK_STORE_PASS",
        "--key-pass",
        "env:SURE_APK_KEY_PASS",
        "--v1-signing-enabled",
        "false",
        "--v2-signing-enabled",
        "true",
        "--v3-signing-enabled",
        "true",
        "--out",
        target,
        source,
      ],
      { env },
    );
    if (result.status !== 0) {
      fail("E_ANDROID_SIGNING", `apksigner sign failed: ${result.stderr.trim()}`);
    }
    const metadata = inspectApk(target, { apksigner });
    if (!metadata.v2 && !metadata.v3) {
      fail("E_ANDROID_SIGNING", "signed APK does not verify with v2 or v3");
    }
    return { apk: target, metadata };
  } finally {
    keystore.cleanup();
  }
}

export function androidAssetFromApk(
  apk: string,
  metadata: ApkMetadata,
  version: string,
  url: string,
): AndroidApkAsset {
  return {
    url,
    sha256: sha256File(apk),
    size: fileSize(apk),
    build: metadata.versionCode.toString(16),
    builtAt: new Date().toISOString(),
    versionCode: metadata.versionCode,
    versionName: metadata.versionName,
    minSdk: metadata.minSdk,
    targetSdk: metadata.targetSdk,
    abi: metadata.abi,
    signerSha256: metadata.signerSha256,
  };
}
