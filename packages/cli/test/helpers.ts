// SPDX-License-Identifier: MIT
// Shared neutral fixtures for the sure-apk tests. No product names, accounts,
// hosts, or secrets.

import { chmodSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";

export function tempDir(prefix = "sure-apk-test-"): string {
  mkdirSync(tmpdir(), { recursive: true });
  return mkdtempSync(join(tmpdir(), prefix));
}

export function removeDir(path: string): void {
  rmSync(path, { recursive: true, force: true });
}

export function writeFile(path: string, content: string): void {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, content);
}

export function validManifest(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    appName: "Example App",
    appId: "com.example.sureapp",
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
    ...overrides,
  };
}

export function writeFixture(dir: string, overrides: Record<string, unknown> = {}): string {
  writeFile(join(dir, "package.json"), `${JSON.stringify({ name: "fixture", version: "0.1.0" }, null, 2)}\n`);
  writeFile(join(dir, "assets", "index.html"), "<!doctype html><title>fixture</title>\n");
  const manifestPath = join(dir, "sure-apk.json");
  writeFile(manifestPath, `${JSON.stringify(validManifest(overrides), null, 2)}\n`);
  return manifestPath;
}

const SIGNER = "a".repeat(64);

export interface FakeTools {
  readonly binDir: string;
  readonly env: NodeJS.ProcessEnv;
}

/** Create fake aapt2/apksigner scripts so tests never need an Android SDK. */
export function fakeAndroidTools(root: string, argvFile: string): FakeTools {
  const binDir = join(root, "fake-bin");
  mkdirSync(binDir, { recursive: true });

  const aapt2 = [
    "#!/bin/sh",
    "# SPDX-License-Identifier: MIT",
    "cat <<'EOF'",
    "package: name='com.example.sureapp' versionCode='1000' versionName='0.1.0'",
    "sdkVersion:'29'",
    "targetSdkVersion:'36'",
    "native-code: 'arm64-v8a' 'x86_64'",
    "EOF",
    "",
  ].join("\n");

  const apksigner = [
    "#!/bin/sh",
    "# SPDX-License-Identifier: MIT",
    'if [ -n "$SURE_TEST_ARGV_FILE" ]; then printf "%s\\n" "$@" >> "$SURE_TEST_ARGV_FILE"; fi',
    'if [ "$1" = "sign" ]; then',
    '  out=""',
    '  prev=""',
    '  for arg in "$@"; do',
    '    if [ "$prev" = "--out" ]; then out="$arg"; fi',
    '    prev="$arg"',
    "  done",
    '  if [ -z "$out" ]; then echo "missing --out" >&2; exit 2; fi',
    '  printf "fake apk payload" > "$out"',
    "  exit 0",
    "fi",
    "cat <<'EOF'",
    "Verifies",
    "Verified using v2 scheme (APK Signature Scheme v2): true",
    "Verified using v3 scheme (APK Signature Scheme v3): true",
    `Signer #1 certificate SHA-256 digest: ${SIGNER}`,
    "EOF",
    "",
  ].join("\n");

  writeFile(join(binDir, "aapt2"), aapt2);
  writeFile(join(binDir, "apksigner"), apksigner);
  chmodSync(join(binDir, "aapt2"), 0o755);
  chmodSync(join(binDir, "apksigner"), 0o755);

  const env: NodeJS.ProcessEnv = {
    ...process.env,
    PATH: `${binDir}:${process.env["PATH"] ?? ""}`,
    ANDROID_HOME: "",
    ANDROID_SDK_ROOT: "",
    SURE_APK_AAPT2: join(binDir, "aapt2"),
    SURE_APK_APKSIGNER: join(binDir, "apksigner"),
    SURE_TEST_ARGV_FILE: argvFile,
  };
  return { binDir, env };
}

export const FAKE_SIGNER_SHA256 = SIGNER;
