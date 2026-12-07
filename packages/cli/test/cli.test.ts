// SPDX-License-Identifier: MIT
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

import { removeDir, tempDir, writeFile } from "./helpers.js";

const bin = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..", "bin", "sure-apk.mjs");

function cli(args: readonly string[], cwd: string, input?: string): { status: number; stdout: string; stderr: string } {
  const result = spawnSync(process.execPath, [bin, ...args], {
    cwd,
    encoding: "utf8",
    input,
    env: { ...process.env },
    timeout: 120_000,
  });
  return { status: result.status ?? 1, stdout: result.stdout ?? "", stderr: result.stderr ?? "" };
}

test("help and version are side-effect free", () => {
  const dir = tempDir();
  try {
    const help = cli(["--help"], dir);
    assert.equal(help.status, 0);
    assert.match(help.stdout, /sure-apk — generic Android packaging CLI/);
    const version = cli(["--version"], dir);
    assert.equal(version.status, 0);
    assert.match(version.stdout.trim(), /^\d+\.\d+\.\d+/);
  } finally {
    removeDir(dir);
  }
});

test("init writes a schema-valid manifest and asset, then version/build --check pass", () => {
  const dir = tempDir();
  try {
    const init = cli(["init"], dir);
    assert.equal(init.status, 0, init.stderr);
    assert.ok(existsSync(join(dir, "sure-apk.json")));
    assert.ok(existsSync(join(dir, "assets", "index.html")));
    const manifest = JSON.parse(readFileSync(join(dir, "sure-apk.json"), "utf8"));
    assert.equal(manifest.versionCodeFormula, "semver-monotonic");

    const version = cli(["version", "--check"], dir);
    assert.equal(version.status, 0, version.stderr);
    assert.match(version.stdout, /versionCode 1000/);

    const check = cli(["build", "--check"], dir);
    assert.equal(check.status, 0, check.stderr);
    assert.match(check.stdout, /check      manifest, assets, and version are valid/);
  } finally {
    removeDir(dir);
  }
});

test("build --dry-run hydrates the template, copies assets, and is repeatable", () => {
  const dir = tempDir();
  try {
    assert.equal(cli(["init"], dir).status, 0);
    const first = cli(["build", "--dry-run"], dir);
    assert.equal(first.status, 0, first.stderr);
    assert.ok(existsSync(join(dir, ".sure-apk", "build", "app", "src", "main", "AndroidManifest.xml")));
    assert.ok(existsSync(join(dir, ".sure-apk", "build", "sure-apk-build-plan.json")));
    const second = cli(["build", "--dry-run"], dir);
    assert.equal(second.status, 0, second.stderr);
    assert.match(second.stdout, /dry-run/);
  } finally {
    removeDir(dir);
  }
});

test("build --check fails when a required asset is missing", () => {
  const dir = tempDir();
  try {
    assert.equal(cli(["init"], dir).status, 0);
    const manifestPath = join(dir, "sure-apk.json");
    const manifest = JSON.parse(readFileSync(manifestPath, "utf8"));
    manifest.requiredAssets = ["index.html", "core.wasm"];
    writeFile(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`);
    const check = cli(["build", "--check"], dir);
    assert.equal(check.status, 1);
    assert.match(check.stderr, /E_ANDROID_MANIFEST_INVALID.*core\.wasm/);
  } finally {
    removeDir(dir);
  }
});

test("merge-manifest merges desktop and Android fragments", () => {
  const dir = tempDir();
  try {
    const sha = "e".repeat(64);
    writeFile(
      join(dir, "android.json"),
      JSON.stringify({
        version: "0.1.0",
        released: "2026-12-06T00:00:00.000Z",
        assets: {
          "android-apk": {
            url: "https://example.com/app.apk",
            sha256: sha,
            size: 10,
            versionCode: 1000,
            versionName: "0.1.0",
            minSdk: 29,
            targetSdk: 36,
            abi: ["arm64-v8a"],
            signerSha256: null,
          },
        },
      }),
    );
    writeFile(
      join(dir, "linux.json"),
      JSON.stringify({
        version: "0.1.0",
        assets: {
          "linux-x64": { url: "https://example.com/app-linux", sha256: sha, size: 10 },
        },
      }),
    );
    const result = cli(["merge-manifest", "--out", "out/latest.json", "android.json", "linux.json"], dir);
    assert.equal(result.status, 0, result.stderr);
    const merged = JSON.parse(readFileSync(join(dir, "out", "latest.json"), "utf8"));
    assert.deepEqual(Object.keys(merged.assets).sort(), ["android-apk", "linux-x64"]);
  } finally {
    removeDir(dir);
  }
});

test("unknown arguments fail closed with E_ANDROID_CLI_ARG", () => {
  const dir = tempDir();
  try {
    const result = cli(["build", "--not-a-flag"], dir);
    assert.equal(result.status, 1);
    assert.match(result.stderr, /E_ANDROID_CLI_ARG/);
  } finally {
    removeDir(dir);
  }
});

test("secrets are rejected on argv before any signing tool runs", () => {
  const dir = tempDir();
  try {
    for (const flag of ["--password", "--storepass", "--key-pass", "--ks-pass"]) {
      const result = cli(["sign", "--apk", "app.apk", flag, "secret"], dir);
      assert.equal(result.status, 1);
      assert.match(result.stderr, /E_ANDROID_CLI_ARG: secrets must not appear on argv/);
      assert.doesNotMatch(result.stdout, /secret/);
    }
  } finally {
    removeDir(dir);
  }
});
