// SPDX-License-Identifier: MIT
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

import { FAKE_SIGNER_SHA256, fakeAndroidTools, removeDir, tempDir, writeFile, writeFixture } from "./helpers.js";

const bin = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..", "bin", "sure-apk.mjs");
const STORE_PASSWORD = "fixture-store-pass";
const KEY_PASSWORD = "fixture-key-pass";
const ALIAS = "fixture-alias";

function cli(args: readonly string[], cwd: string, env: NodeJS.ProcessEnv, input?: string) {
  const result = spawnSync(process.execPath, [bin, ...args], {
    cwd,
    env,
    encoding: "utf8",
    input,
    timeout: 120_000,
  });
  return { status: result.status ?? 1, stdout: result.stdout ?? "", stderr: result.stderr ?? "" };
}

function secretEnv(root: string, argvFile: string): NodeJS.ProcessEnv {
  const tools = fakeAndroidTools(root, argvFile);
  return {
    ...tools.env,
    ANDROID_KEYSTORE_B64: Buffer.from("fixture keystore bytes").toString("base64"),
    ANDROID_KEYSTORE_PASSWORD: STORE_PASSWORD,
    ANDROID_KEY_ALIAS: ALIAS,
    ANDROID_KEY_PASSWORD: KEY_PASSWORD,
  };
}

test("sign reads a base64 keystore and passwords from env, never argv", () => {
  const dir = tempDir();
  try {
    writeFixture(dir);
    const apk = join(dir, "app-unsigned.apk");
    writeFile(apk, "unsigned apk bytes");
    const argvFile = join(dir, "argv.txt");
    const env = secretEnv(dir, argvFile);
    const result = cli(
      [
        "sign",
        "--apk",
        apk,
        "--out",
        join(dir, "app-signed.apk"),
        "--latest",
        join(dir, "dist", "latest.json"),
        "--url",
        "https://example.com/app.apk",
      ],
      dir,
      env,
    );
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /version    0\.1\.0 \(versionCode 1000\)/);
    assert.match(result.stdout, new RegExp(`signer     ${FAKE_SIGNER_SHA256}`));

    const latest = JSON.parse(readFileSync(join(dir, "dist", "latest.json"), "utf8"));
    const asset = latest.assets["android-apk"];
    assert.equal(asset.versionCode, 1000);
    assert.equal(asset.minSdk, 29);
    assert.deepEqual(asset.abi, ["arm64-v8a", "x86_64"]);
    assert.equal(asset.signerSha256, FAKE_SIGNER_SHA256);
    assert.equal(typeof asset.sha256, "string");

    const recorded = readFileSync(argvFile, "utf8");
    assert.match(recorded, /--ks-pass\nenv:SURE_APK_STORE_PASS/);
    assert.match(recorded, /--key-pass\nenv:SURE_APK_KEY_PASS/);
    assert.doesNotMatch(recorded, new RegExp(STORE_PASSWORD));
    assert.doesNotMatch(recorded, new RegExp(KEY_PASSWORD));
  } finally {
    removeDir(dir);
  }
});

test("sign accepts stdin JSON secrets and --no-latest", () => {
  const dir = tempDir();
  try {
    writeFixture(dir);
    const apk = join(dir, "app-unsigned.apk");
    writeFile(apk, "unsigned apk bytes");
    const argvFile = join(dir, "argv.txt");
    const tools = fakeAndroidTools(dir, argvFile);
    const env: NodeJS.ProcessEnv = { ...tools.env };
    delete env["ANDROID_KEYSTORE_B64"];
    delete env["ANDROID_KEYSTORE_PASSWORD"];
    delete env["ANDROID_KEY_ALIAS"];
    delete env["ANDROID_KEY_PASSWORD"];
    const secrets = JSON.stringify({
      keystoreB64: Buffer.from("fixture keystore bytes").toString("base64"),
      keystorePassword: STORE_PASSWORD,
      keyAlias: ALIAS,
      keyPassword: KEY_PASSWORD,
    });
    const result = cli(
      ["sign", "--apk", apk, "--stdin", "--no-latest", "--out", join(dir, "app-signed.apk")],
      dir,
      env,
      secrets,
    );
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /signed/);
    const recorded = readFileSync(argvFile, "utf8");
    assert.doesNotMatch(recorded, new RegExp(STORE_PASSWORD));
    assert.doesNotMatch(recorded, new RegExp(KEY_PASSWORD));
  } finally {
    removeDir(dir);
  }
});

test("manifest writes latest.json from an APK and verify accepts it", () => {
  const dir = tempDir();
  try {
    writeFixture(dir);
    const apk = join(dir, "app.apk");
    writeFile(apk, "fake apk payload");
    const argvFile = join(dir, "argv.txt");
    const env = secretEnv(dir, argvFile);

    const manifest = cli(
      [
        "manifest",
        "--apk",
        apk,
        "--manifest",
        "sure-apk.json",
        "--out",
        join(dir, "dist", "latest.json"),
        "--url",
        "https://example.com/app.apk",
      ],
      dir,
      env,
    );
    assert.equal(manifest.status, 0, manifest.stderr);
    assert.match(manifest.stdout, /manifest .*latest\.json \(android-apk\)/);

    const verify = cli(
      ["verify", "--manifest", "sure-apk.json", "--apk", apk, "--latest", join(dir, "dist", "latest.json")],
      dir,
      env,
    );
    assert.equal(verify.status, 0, verify.stderr);
    assert.match(verify.stdout, /manifest .* valid/);
    assert.match(verify.stdout, /sha256 and signer match/);
  } finally {
    removeDir(dir);
  }
});

test("verify rejects a latest.json whose versionCode does not match the manifest", () => {
  const dir = tempDir();
  try {
    writeFixture(dir);
    const apk = join(dir, "app.apk");
    writeFile(apk, "fake apk payload");
    const argvFile = join(dir, "argv.txt");
    const env = secretEnv(dir, argvFile);
    writeFile(
      join(dir, "dist", "latest.json"),
      JSON.stringify({
        version: "0.1.0",
        assets: {
          "android-apk": {
            url: "https://example.com/app.apk",
            sha256: "f".repeat(64),
            size: 10,
            versionCode: 999,
            versionName: "0.1.0",
            minSdk: 29,
            targetSdk: 36,
            abi: ["arm64-v8a"],
            signerSha256: null,
          },
        },
      }),
    );
    const result = cli(
      ["verify", "--manifest", "sure-apk.json", "--latest", join(dir, "dist", "latest.json")],
      dir,
      env,
    );
    assert.equal(result.status, 1);
    assert.match(result.stderr, /versionCode 999 does not match derived 1000/);
  } finally {
    removeDir(dir);
  }
});
