// SPDX-License-Identifier: MIT
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";

import {
  CAPABILITIES,
  normalizeManifest,
  readManifest,
  schemaPath,
  validateAgainstSchema,
} from "../src/schema.js";
import { validManifest, writeFixture, tempDir, removeDir } from "./helpers.js";

function errorsFor(overrides: Record<string, unknown>): string[] {
  return validateAgainstSchema(validManifest(overrides)).map((error) => `${error.path} ${error.message}`);
}

test("a minimal manifest validates and normalizes defaults", () => {
  const manifest = normalizeManifest(validManifest());
  assert.equal(manifest.appId, "com.example.sureapp");
  assert.deepEqual(manifest.abiFilters, ["arm64-v8a", "x86_64"]);
  assert.equal(manifest.fgsType, null);
  assert.equal(manifest.flagSecure, "none");
  assert.deepEqual(manifest.plugins, []);
});

test("the schema exposes exactly the base capability set", () => {
  const schema = JSON.parse(readFileSync(schemaPath(), "utf8")) as Record<string, unknown>;
  const defs = schema["$defs"] as Record<string, unknown>;
  const capability = defs["capability"] as Record<string, unknown>;
  assert.deepEqual(capability["enum"], [...CAPABILITIES]);
});

test("invalid identity, SDK, ABI, capability, and unknown fields fail", () => {
  assert.ok(errorsFor({ appId: "nodots" }).some((error) => error.includes("appId")));
  assert.ok(errorsFor({ minSdk: 28 }).some((error) => error.includes("minSdk")));
  assert.ok(errorsFor({ capabilities: ["camera"] }).some((error) => error.includes("capabilities")));
  assert.ok(errorsFor({ abiFilters: ["armeabi-v7a"] }).some((error) => error.includes("abiFilters")));
  assert.ok(errorsFor({ capabilities: ["keystore", "keystore"] }).some((error) => error.includes("duplicate")));
  assert.ok(errorsFor({ mystery: true }).some((error) => error.includes("not allowed")));
  assert.ok(errorsFor({ updateUrl: "http://example.com/latest.json" }).some((error) => error.includes("updateUrl")));
});

test("semantic checks reject cross-field contradictions", () => {
  assert.throws(
    () => normalizeManifest(validManifest({ minSdk: 34, targetSdk: 33 })),
    /E_ANDROID_MANIFEST_INVALID/,
  );
  assert.throws(
    () => normalizeManifest(validManifest({ capabilities: ["foreground-service"], fgsType: null })),
    /fgsType/,
  );
  assert.throws(
    () => normalizeManifest(validManifest({ fgsType: "specialUse" })),
    /foreground-service/,
  );
  assert.throws(
    () => normalizeManifest(validManifest({ requiredAssets: ["../index.html"] })),
    /relative path/,
  );
});

test("readManifest rejects invalid JSON with the manifest error code", () => {
  const dir = tempDir();
  try {
    const path = join(dir, "sure-apk.json");
    writeFixture(dir, { appId: "bad" });
    assert.throws(() => readManifest(path), /E_ANDROID_MANIFEST_INVALID/);
  } finally {
    removeDir(dir);
  }
});
