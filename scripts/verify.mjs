#!/usr/bin/env node
// SPDX-License-Identifier: MIT

import { spawnSync } from "node:child_process";
import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { dirname, extname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const failures = [];
const checks = [];
const runGradle = process.argv.includes("--gradle") || process.env.SURE_VERIFY_GRADLE === "1";

function ok(message) {
  checks.push(message);
  console.log(`ok   ${message}`);
}

function fail(message) {
  failures.push(message);
  console.error(`FAIL ${message}`);
}

function read(path) {
  return readFileSync(join(root, path), "utf8");
}

function assert(condition, message) {
  if (condition) ok(message);
  else fail(message);
}

function run(command, args) {
  console.log(`\n$ ${command} ${args.join(" ")}`);
  const result = spawnSync(command, args, {
    cwd: root,
    stdio: "inherit",
    env: process.env,
    shell: false,
  });
  if (result.status !== 0) fail(`${command} ${args.join(" ")} exited ${result.status ?? "null"}`);
}

function walk(directory, output) {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const absolute = join(directory, entry.name);
    const rel = relative(root, absolute);
    if (
      entry.isDirectory() &&
      (entry.name === ".git" ||
        entry.name === "node_modules" ||
        entry.name === "dist" ||
        entry.name === "build" ||
        entry.name === ".gradle" ||
        entry.name === ".positronic" ||
        entry.name === "spike" ||
        rel.startsWith("packages/android-runtime/build"))
    ) {
      continue;
    }
    if (entry.isDirectory()) {
      walk(absolute, output);
    } else if (entry.isFile()) {
      output.push(rel);
    }
  }
}

function isBinary(path) {
  return [".jar", ".apk", ".aar", ".dex", ".so", ".class", ".bin", ".png", ".jpg", ".jpeg", ".webp"].includes(
    extname(path).toLowerCase(),
  );
}

const expectedSpdx = /SPDX-License-Identifier:\s*(MIT|Apache-2\.0)/;

function checkSpdx(files) {
  let checked = 0;
  for (const file of files) {
    if (isBinary(file)) continue;
    if (file === "LICENSE" || file === "package-lock.json" || file === "local.properties") continue;
    if (file === ".security-gate.json") continue;
    if (file.endsWith(".tsbuildinfo") || file.endsWith(".log")) continue;
    const text = read(file).slice(0, 4096);
    if (!expectedSpdx.test(text)) {
      fail(`missing SPDX header: ${file}`);
      continue;
    }
    const firstParty =
      file.startsWith("packages/") ||
      file.startsWith("scripts/") ||
      file.startsWith("docs/") ||
      file.startsWith(".github/") ||
      file.endsWith(".md") ||
      file === "package.json" ||
      file === "tsconfig.base.json" ||
      file === "settings.gradle.kts" ||
      file === "build.gradle.kts" ||
      file === "gradle.properties";
    if (firstParty && !/SPDX-License-Identifier:\s*MIT/.test(text)) {
      fail(`first-party SPDX is not MIT: ${file}`);
      continue;
    }
    checked += 1;
  }
  ok(`SPDX headers present on ${checked} text files`);
}

function checkIpv4(files) {
  // Only valid IPv4 octets count; four-part vendor version strings (for
  // example WebView 133.0.6943.137) are not addresses.
  const pattern =
    /\b(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)\b/;
  const offenders = [];
  for (const file of files) {
    if (isBinary(file) || file === "package-lock.json" || file === "local.properties") continue;
    if (file === ".security-gate.json") continue;
    if (file.includes("verification-metadata.xml")) continue;
    const text = read(file);
    if (pattern.test(text)) offenders.push(file);
  }
  assert(offenders.length === 0, `no literal IPv4 addresses (${offenders.join(", ") || "clean"})`);
}

function checkProductNeutrality(files) {
  const pattern = /\b(IMAP|SMTP|MIME|xterm|PTY|SSH|threads?|draft)\b/i;
  const source = files.filter(
    (file) =>
      (file.startsWith("packages/bridge-js/src/") || file.startsWith("packages/android-runtime/src/main/")) &&
      /\.(ts|kt|kts|xml|html|js)$/.test(file),
  );
  const offenders = source.filter((file) => pattern.test(read(file)));
  assert(offenders.length === 0, `runtime code is product-neutral (${offenders.join(", ") || "clean"})`);
}

function checkHtmlSinks(files) {
  const pattern = /\b(innerHTML|outerHTML|insertAdjacentHTML|document\.write)\b/;
  const source = files.filter(
    (file) =>
      (file.startsWith("packages/bridge-js/") || file.startsWith("packages/android-runtime/src/")) &&
      /\.(ts|kt|js|html)$/.test(file),
  );
  const offenders = source.filter((file) => pattern.test(read(file)));
  assert(offenders.length === 0, `no HTML string sinks in bridge/runtime (${offenders.join(", ") || "clean"})`);
}

function checkNoLocalFileUrl(files) {
  const source = files.filter(
    (file) =>
      (file.startsWith("packages/bridge-js/src/") || file.startsWith("packages/android-runtime/src/main/")) &&
      /\.(ts|kt|kts|xml|js)$/.test(file),
  );
  const offenders = source.filter((file) => /(["'`])file:\/\//.test(read(file)));
  assert(offenders.length === 0, `no file:// URLs in runtime code (${offenders.join(", ") || "clean"})`);
}

function checkWorkflowPins() {
  const workflow = read(".github/workflows/ci.yml");
  const uses = [...workflow.matchAll(/^\s*uses:\s*(\S+)/gm)].map((match) => match[1]);
  const unpinned = uses.filter((value) => !/@[0-9a-f]{40}$/.test(value));
  assert(uses.length > 0 && unpinned.length === 0, `CI actions are pinned by commit SHA (${unpinned.join(", ") || "all pinned"})`);
  assert(
    existsSync(join(root, ".github/workflows/ci-gate.yml")) &&
      read(".github/workflows/ci-gate.yml").includes("gate-ref: 2d4e04655f4891ca44d2da9495a7347aed59fe17"),
    "existing pinned security gate is unchanged",
  );
  assert(existsSync(join(root, ".github/workflows/repo-hygiene.yml")), "repository hygiene workflow is present");
}

function checkPackagePolicy() {
  const rootPackage = JSON.parse(read("package.json"));
  assert(rootPackage.private === true, "root package is private");
  assert(rootPackage.name === "@shing.wong/sure-android-helper", "root package name is correct");
  assert(
    rootPackage.workspaces?.includes("packages/*"),
    "root package declares the packages/* workspace",
  );
  for (const script of ["build", "test", "lint", "verify"]) {
    assert(typeof rootPackage.scripts?.[script] === "string", `root script '${script}' exists`);
  }
  assert(!rootPackage.dependencies || Object.keys(rootPackage.dependencies).length === 0, "root has zero runtime dependencies");
  assert(
    Object.keys(rootPackage.devDependencies ?? {}).every((name) => name === "typescript" || name === "@types/node"),
    "root dev dependencies are limited to TypeScript and Node types",
  );
  const bridge = JSON.parse(read("packages/bridge-js/package.json"));
  assert(!bridge.dependencies || Object.keys(bridge.dependencies).length === 0, "bridge-js has zero runtime dependencies");
  assert(existsSync(join(root, "package-lock.json")), "package-lock.json is committed");
}

function checkPinnedToolchain() {
  const wrapper = read("gradle/wrapper/gradle-wrapper.properties");
  assert(wrapper.includes("gradle-8.11.1-bin.zip"), "Gradle wrapper is pinned to 8.11.1");
  assert(/distributionSha256Sum=[0-9a-f]{64}/.test(wrapper), "Gradle wrapper has a SHA-256 checksum");
  const build = read("build.gradle.kts");
  assert(build.includes('id("com.android.library") version "8.10.1"'), "AGP is pinned to 8.10.1");
  assert(build.includes('id("org.jetbrains.kotlin.android") version "2.1.21"'), "Kotlin is pinned to 2.1.21");
  const runtime = read("packages/android-runtime/build.gradle.kts");
  assert(runtime.includes("compileSdk = 36") && runtime.includes("targetSdk = 36"), "compile/target SDK are 36");
  assert(runtime.includes("minSdk = 29"), "minSdk is 29");
  assert(runtime.includes('androidx.webkit:webkit:1.14.0'), "androidx.webkit is pinned to 1.14.0");
  assert(
    existsSync(join(root, "gradle/verification-metadata.xml")) &&
      read("gradle/verification-metadata.xml").includes("<verify-metadata>true</verify-metadata>"),
    "Gradle dependency verification is enabled",
  );
}

function checkGradleSdk() {
  const localProperties = join(root, "local.properties");
  if (!runGradle) return;
  if (!process.env.ANDROID_HOME && !process.env.ANDROID_SDK_ROOT && !existsSync(localProperties)) {
    fail("--gradle requires ANDROID_HOME, ANDROID_SDK_ROOT, or local.properties");
    return;
  }
  run(process.platform === "win32" ? "gradlew.bat" : "./gradlew", [
    ":android-runtime:testDebugUnitTest",
    "--no-daemon",
  ]);
}

if (Number(process.versions.node.split(".")[0]) < 22) {
  fail(`Node 22 or newer is required (found ${process.versions.node})`);
} else {
  ok(`Node ${process.versions.node}`);
}

const files = [];
walk(root, files);
files.sort();

checkPackagePolicy();
checkSpdx(files);
checkIpv4(files);
checkProductNeutrality(files);
checkHtmlSinks(files);
checkNoLocalFileUrl(files);
checkWorkflowPins();
checkPinnedToolchain();

run(process.platform === "win32" ? "npm.cmd" : "npm", ["run", "build"]);
run(process.platform === "win32" ? "npm.cmd" : "npm", ["test"]);
run(process.platform === "win32" ? "npm.cmd" : "npm", ["run", "lint"]);
checkGradleSdk();

console.log(`\n${checks.length} checks passed, ${failures.length} failed`);
if (failures.length > 0) {
  for (const failure of failures) console.error(`- ${failure}`);
  process.exit(1);
}
