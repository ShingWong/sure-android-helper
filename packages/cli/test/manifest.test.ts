// SPDX-License-Identifier: MIT
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";

import {
  buildAndroidFragment,
  findAsset,
  mergeReleaseManifests,
  type ReleaseManifest,
} from "../src/manifest.js";
import { FAKE_SIGNER_SHA256, removeDir, tempDir } from "./helpers.js";

const SHA = "b".repeat(64);

function baseOptions(overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    sha256: SHA,
    size: 1234,
    versionCode: 1000,
    versionName: "0.1.0",
    minSdk: 29,
    targetSdk: 36,
    abi: ["arm64-v8a"],
    signerSha256: FAKE_SIGNER_SHA256,
    version: "0.1.0",
    released: "2026-12-06T00:00:00.000Z",
    repo: "example/app",
    tag: "v0.1.0",
    assetName: "app-1000.apk",
    ...overrides,
  };
}

test("builds a shared-shape fragment with additive Android fields", () => {
  const manifest = buildAndroidFragment(baseOptions() as never);
  const asset = findAsset(manifest, "android-apk");
  assert.ok(asset !== undefined);
  assert.equal(asset["sha256"], SHA);
  assert.equal(asset["size"], 1234);
  assert.equal(asset["build"], (1000).toString(16));
  assert.equal(asset["versionCode"], 1000);
  assert.equal(asset["minSdk"], 29);
  assert.deepEqual(asset["abi"], ["arm64-v8a"]);
  assert.equal(
    asset["url"],
    "https://github.com/example/app/releases/download/v0.1.0/app-1000.apk",
  );
});

test("writes the fragment and keeps the generic asset shape", () => {
  const dir = tempDir();
  try {
    const out = join(dir, "latest.json");
    const manifest = buildAndroidFragment(baseOptions({ out }) as never);
    assert.deepEqual(JSON.parse(readFileSync(out, "utf8")), manifest);
    const asset = manifest.assets["android-apk"]!;
    assert.equal(typeof asset["url"], "string");
    assert.equal(typeof asset["sha256"], "string");
    assert.equal(typeof asset["size"], "number");
  } finally {
    removeDir(dir);
  }
});

test("rejects malformed Android metadata and insecure URLs", () => {
  assert.throws(() => buildAndroidFragment(baseOptions({ sha256: "abc" }) as never), /sha256/);
  assert.throws(() => buildAndroidFragment(baseOptions({ size: 0 }) as never), /size/);
  assert.throws(() => buildAndroidFragment(baseOptions({ minSdk: 28 }) as never), /minSdk/);
  assert.throws(() => buildAndroidFragment(baseOptions({ abi: ["armeabi-v7a"] }) as never), /abi/);
  assert.throws(
    () => buildAndroidFragment(baseOptions({ repo: undefined, tag: undefined, url: "http://example.com/app.apk" }) as never),
    /https/,
  );
  assert.throws(
    () => buildAndroidFragment(baseOptions({ repo: undefined, tag: undefined, url: "http://localhost:8080/app.apk" }) as never),
    /https/,
  );
  assert.doesNotThrow(() =>
    buildAndroidFragment(
      baseOptions({ repo: undefined, tag: undefined, url: "http://localhost:8080/app.apk", allowLoopback: true }) as never,
    ),
  );
});

test("merges fragments and rejects drift and duplicates", () => {
  const android = buildAndroidFragment(baseOptions() as never);
  const desktop: ReleaseManifest = {
    version: "0.1.0",
    released: "2026-12-05T00:00:00.000Z",
    assets: {
      "linux-x64": {
        url: "https://github.com/example/app/releases/download/v0.1.0/app-linux-x64",
        sha256: "c".repeat(64),
        size: 999,
      },
    },
  };
  const merged = mergeReleaseManifests([android, desktop]);
  assert.deepEqual(Object.keys(merged.assets).sort(), ["android-apk", "linux-x64"]);
  assert.equal(merged.released, "2026-12-06T00:00:00.000Z");
  assert.throws(
    () => mergeReleaseManifests([android, { ...desktop, version: "0.2.0" }]),
    /expected 0.1.0/,
  );
  assert.throws(() => mergeReleaseManifests([android, android]), /duplicate asset key/);
});

test("desktop installers select an exact key and ignore the Android entry", () => {
  const android = buildAndroidFragment(baseOptions() as never);
  const desktop: ReleaseManifest = {
    version: "0.1.0",
    assets: {
      "linux-x64": {
        url: "https://github.com/example/app/releases/download/v0.1.0/app-linux-x64",
        sha256: "d".repeat(64),
        size: 42,
      },
    },
  };
  const merged = mergeReleaseManifests([android, desktop]);
  // install.sh selects "linux-x64"; install.ps1 indexes assets["win32-x64"].
  // Neither iterates unknown keys, so "android-apk" is inert for desktop.
  assert.equal(findAsset(merged, "linux-x64")!["size"], 42);
  assert.equal(findAsset(merged, "win32-x64"), undefined);
  assert.ok(findAsset(merged, "android-apk")!["versionCode"] === 1000);
});
