// SPDX-License-Identifier: MIT
import assert from "node:assert/strict";
import { join } from "node:path";
import { test } from "node:test";

import { normalizeManifest } from "../src/schema.js";
import {
  assertMonotonic,
  deriveVersion,
  deriveVersionCode,
  parseSemver,
  versionCodeFromReleaseManifest,
} from "../src/version.js";
import { removeDir, tempDir, validManifest, writeFixture } from "./helpers.js";

test("semver-monotonic derives a stable, increasing versionCode", () => {
  assert.equal(deriveVersionCode(parseSemver("0.0.1"), "semver-monotonic"), 1);
  assert.equal(deriveVersionCode(parseSemver("0.1.0"), "semver-monotonic"), 1000);
  assert.equal(deriveVersionCode(parseSemver("1.2.3"), "semver-monotonic"), 1_002_003);
  assert.equal(deriveVersionCode(parseSemver("2.0.0"), "semver-monotonic"), 2_000_000);
  assert.equal(deriveVersionCode(parseSemver("1.2.3-rc.1"), "semver-monotonic"), 1_002_003);
  assert.throws(() => parseSemver("1.2"), /E_ANDROID_MANIFEST_INVALID/);
  assert.throws(() => parseSemver("1.2.beta"), /E_ANDROID_MANIFEST_INVALID/);
});

test("deriveVersion reads the single version source", () => {
  const dir = tempDir();
  try {
    writeFixture(dir, {});
    const manifest = normalizeManifest(validManifest());
    const derived = deriveVersion(manifest, dir);
    assert.equal(derived.versionName, "0.1.0");
    assert.equal(derived.versionCode, 1000);
  } finally {
    removeDir(dir);
  }
});

test("version source must exist and carry a version", () => {
  const dir = tempDir();
  try {
    writeFixture(dir, { versionSource: "missing.json" });
    assert.throws(() => deriveVersion(normalizeManifest(validManifest({ versionSource: "missing.json" })), dir));
  } finally {
    removeDir(dir);
  }
});

test("monotonic checks reject equal or lower codes", () => {
  assert.doesNotThrow(() => assertMonotonic(1001, 1000, "previous"));
  assert.throws(() => assertMonotonic(1000, 1000, "previous"), /must be greater/);
  assert.throws(() => assertMonotonic(999, 1000, "previous"), /must be greater/);
  assert.throws(() => assertMonotonic(1, 0, "previous"), /positive integer/);
});

test("release manifest versionCode is read from the Android asset", () => {
  const value = { assets: { "android-apk": { versionCode: 1000 }, "linux-x64": { versionCode: 99 } } };
  assert.equal(versionCodeFromReleaseManifest(value), 1000);
  assert.equal(versionCodeFromReleaseManifest({ assets: {} }), undefined);
});

test("version derives inside an explicit fixture directory", () => {
  const dir = tempDir();
  try {
    writeFixture(dir, {});
    const manifest = normalizeManifest(validManifest());
    const derived = deriveVersion(manifest, join(dir));
    assert.equal(derived.semver.major, 0);
  } finally {
    removeDir(dir);
  }
});
