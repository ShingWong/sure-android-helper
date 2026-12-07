// SPDX-License-Identifier: MIT
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { test } from "node:test";

import { normalizeManifest } from "../src/schema.js";
import { hydrateProject, validateAssets } from "../src/template.js";
import { deriveVersion } from "../src/version.js";
import { removeDir, tempDir, validManifest, writeFixture } from "./helpers.js";

function hydrate(manifestOverrides: Record<string, unknown> = {}) {
  const dir = tempDir();
  const manifestPath = writeFixture(dir, manifestOverrides);
  const manifest = normalizeManifest(JSON.parse(readFileSync(manifestPath, "utf8")));
  const version = deriveVersion(manifest, dir);
  const workDir = join(dir, "work");
  const result = hydrateProject({ manifest, manifestDir: dir, workDir, version });
  return { dir, workDir, result };
}

test("hydration replaces every placeholder and copies consumer assets", () => {
  const { dir, workDir, result } = hydrate();
  try {
    const build = readFileSync(
      join(workDir, "app", "build.gradle.kts"),
      "utf8",
    );
    assert.match(build, /namespace = "com\.example\.sureapp"/);
    assert.match(build, /versionCode = 1000/);
    const manifest = readFileSync(join(workDir, "app", "src", "main", "AndroidManifest.xml"), "utf8");
    assert.doesNotMatch(manifest, /\{\{/);
    const activity = readFileSync(
      join(workDir, "app", "src", "main", "kotlin", "com", "example", "sureapp", "MainActivity.kt"),
      "utf8",
    );
    assert.match(activity, /package com\.example\.sureapp/);
    assert.match(activity, /GenericPorts\.handlers\(this, setOf\("keystore", "sqlite"\)\)/);
    assert.ok(existsSync(join(workDir, "app", "src", "main", "assets", "index.html")));
    assert.equal(existsSync(join(workDir, "app", "src", "main", "assets", "placeholder.txt")), false);
    assert.equal(result.plan.versionCode, 1000);
    assert.equal(result.plan.assets, 1);
  } finally {
    removeDir(dir);
  }
});

test("capabilities map to permissions and components", () => {
  const { dir, workDir } = hydrate({
    capabilities: ["keystore", "sqlite", "tcp-tls", "dns", "http", "foreground-service", "updater"],
    fgsType: "specialUse",
    updateUrl: "https://example.com/app/latest.json",
  });
  try {
    const manifest = readFileSync(join(workDir, "app", "src", "main", "AndroidManifest.xml"), "utf8");
    assert.match(manifest, /android\.permission\.INTERNET/);
    assert.match(manifest, /android\.permission\.ACCESS_NETWORK_STATE/);
    assert.match(manifest, /android\.permission\.FOREGROUND_SERVICE/);
    assert.match(manifest, /android\.permission\.FOREGROUND_SERVICE_SPECIAL_USE/);
    assert.match(manifest, /android\.permission\.POST_NOTIFICATIONS/);
    assert.match(manifest, /android\.permission\.REQUEST_INSTALL_PACKAGES/);
    assert.match(manifest, /ForegroundKeeperService/);
    assert.match(manifest, /androidx\.core\.content\.FileProvider/);
    // Permissions are deduplicated even though three capabilities need INTERNET.
    assert.equal((manifest.match(/android\.permission\.INTERNET/g) ?? []).length, 1);
    const config = readFileSync(join(workDir, "app", "src", "main", "res", "values", "sure_apk_config.xml"), "utf8");
    assert.match(config, /https:\/\/example\.com\/app\/latest\.json/);
    const activity = readFileSync(
      join(workDir, "app", "src", "main", "kotlin", "com", "example", "sureapp", "MainActivity.kt"),
      "utf8",
    );
    assert.match(activity, /GenericPorts\.handlers\(this, setOf\("keystore", "sqlite", "tcp-tls", "dns", "http", "foreground-service", "updater"\)\)/);
  } finally {
    removeDir(dir);
  }
});

test("base shell requests no permission", () => {
  const { dir, workDir } = hydrate({ capabilities: [] });
  try {
    const manifest = readFileSync(join(workDir, "app", "src", "main", "AndroidManifest.xml"), "utf8");
    assert.doesNotMatch(manifest, /uses-permission/);
    assert.doesNotMatch(manifest, /uses-feature/);
  } finally {
    removeDir(dir);
  }
});

test("missing required assets fail before Gradle", () => {
  const dir = tempDir();
  try {
    writeFixture(dir, { requiredAssets: ["index.html", "core.wasm"] });
    const manifest = normalizeManifest(JSON.parse(readFileSync(join(dir, "sure-apk.json"), "utf8")));
    assert.throws(() => validateAssets(manifest, dir), /core\.wasm/);
  } finally {
    removeDir(dir);
  }
});

test("refuses to overwrite a non-generated work directory", () => {
  const { dir } = hydrate();
  try {
    const manifest = normalizeManifest(JSON.parse(readFileSync(join(dir, "sure-apk.json"), "utf8")));
    const version = deriveVersion(manifest, dir);
    assert.throws(
      () => hydrateProject({ manifest, manifestDir: dir, workDir: join(dir, "assets"), version }),
      /refusing to overwrite/,
    );
  } finally {
    removeDir(dir);
  }
});
