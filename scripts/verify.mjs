#!/usr/bin/env node
// SPDX-License-Identifier: MIT

import { spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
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

function run(command, args, options = {}) {
  console.log(`\n$ ${command} ${args.join(" ")}`);
  const result = spawnSync(command, args, {
    cwd: options.cwd ?? root,
    stdio: "inherit",
    env: process.env,
    shell: false,
  });
  if (result.status !== 0) fail(`${command} ${args.join(" ")} exited ${result.status ?? "null"}`);
  return result.status === 0;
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
    if (file === ".git") continue;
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
    if (file === ".git") continue;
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

function checkVersionConsistency() {
  const packages = [
    "package.json",
    "packages/bridge-js/package.json",
    "packages/cli/package.json",
    "packages/android-runtime/package.json",
  ];
  const versions = packages.map((path) => JSON.parse(read(path)).version);
  assert(
    versions.every((version) => version === "0.1.0"),
    `workspace versions are 0.1.0 (${versions.join(", ")})`,
  );
  assert(
    /bridgeVersion:\s*String\s*=\s*"0\.1\.0"/.test(
      read("packages/android-runtime/src/main/kotlin/com/shingwong/sure/android/BridgeRouter.kt"),
    ),
    "bridgeVersion is 0.1.0",
  );
  assert(
    /clientVersion:\s*options\.clientVersion\s*\?\?\s*"0\.1\.0"/.test(
      read("packages/bridge-js/src/bridge.ts"),
    ),
    "bridge-js clientVersion is 0.1.0",
  );
}

function checkRegressionContracts() {
  const updater = read(
    "packages/android-runtime/src/main/kotlin/com/shingwong/sure/android/ApkUpdater.kt",
  );
  assert(/android-apk/.test(updater), "updater unwraps the sure-apk assets[android-apk] shape");
  assert(/FLAG_MUTABLE/.test(updater), "installer callback is mutable on Android 12+");
  assert(
    /STATUS_PENDING_USER_ACTION/.test(updater) && /Intent\.EXTRA_INTENT/.test(updater),
    "installer receiver launches the system consent intent",
  );
  const tcp = read(
    "packages/android-runtime/src/main/kotlin/com/shingwong/sure/android/TcpTlsPort.kt",
  );
  assert(/awaitCreditForRead/.test(tcp), "TCP reads are gated by byte credit");
  assert(
    /MAX_OUTBOUND_QUEUE_BYTES/.test(
      read("packages/android-runtime/src/main/kotlin/com/shingwong/sure/android/BridgeRouter.kt"),
    ),
    "outbound stream queue is capped",
  );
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

function checkSchemaContract() {
  const schemaPath = join(root, "schema", "sure-apk.schema.json");
  assert(existsSync(schemaPath), "canonical sure-apk schema exists");
  const schema = JSON.parse(readFileSync(schemaPath, "utf8"));
  const mirrorPath = join(root, "packages", "cli", "schema", "sure-apk.schema.json");
  assert(existsSync(mirrorPath), "npm-shipped schema mirror exists");
  assert(
    readFileSync(schemaPath).equals(readFileSync(mirrorPath)),
    "canonical and npm-shipped schema are byte-identical",
  );
  const required = schema.required ?? [];
  for (const field of [
    "appName",
    "appId",
    "versionSource",
    "versionCodeFormula",
    "assetsDir",
    "requiredAssets",
    "minSdk",
    "compileSdk",
    "targetSdk",
    "abiFilters",
    "capabilities",
  ]) {
    assert(required.includes(field), `schema requires ${field}`);
  }
  const capabilities = schema.$defs?.capability?.enum ?? [];
  assert(
    JSON.stringify(capabilities) ===
      JSON.stringify([
        "keystore",
        "sqlite",
        "tcp-tls",
        "dns",
        "http",
        "foreground-service",
        "updater",
      ]),
    "schema capability enum is the locked base set",
  );
  assert(schema.properties?.minSdk?.minimum === 29, "schema minSdk floor is 29");
  const abi = schema.properties?.abiFilters?.items?.enum ?? [];
  assert(
    JSON.stringify(abi) === JSON.stringify(["arm64-v8a", "x86_64"]),
    "schema ABI enum excludes 32-bit",
  );
  assert(
    (schema.properties?.updateUrl?.pattern ?? "").includes("https://"),
    "schema updateUrl is HTTPS-only",
  );
}

function checkCliPackage() {
  const cli = JSON.parse(read("packages/cli/package.json"));
  assert(cli.name === "@shing.wong/sure-apk", "CLI package is @shing.wong/sure-apk");
  assert(cli.bin?.["sure-apk"] === "./bin/sure-apk.mjs", "CLI exposes the sure-apk bin");
  assert(cli.engines?.node === ">=22", "CLI requires Node 22+");
  assert(
    !cli.dependencies || Object.keys(cli.dependencies).length === 0,
    "CLI has zero runtime dependencies",
  );
  assert(cli.files?.includes("schema"), "CLI tarball ships the schema");
  for (const script of ["build", "test", "lint"]) {
    assert(typeof cli.scripts?.[script] === "string", `CLI script '${script}' exists`);
  }
  const source = ["packages/cli/src/index.ts", "packages/cli/src/schema.ts", "packages/cli/src/version.ts"];
  for (const file of source) assert(existsSync(join(root, file)), `${file} exists`);
}

function checkTemplateContract() {
  for (const file of [
    "template/settings.gradle.kts.tmpl",
    "template/build.gradle.kts.tmpl",
    "template/app/build.gradle.kts.tmpl",
    "template/app/src/main/AndroidManifest.xml.tmpl",
    "template/app/src/main/assets/placeholder.txt",
    "template/gradle/wrapper/gradle-wrapper.properties",
  ]) {
    assert(existsSync(join(root, file)), `template file exists: ${file}`);
  }
  const rootBuild = read("template/build.gradle.kts.tmpl");
  assert(rootBuild.includes('id("com.android.application") version "8.10.1"'), "template pins AGP 8.10.1");
  assert(rootBuild.includes('id("org.jetbrains.kotlin.android") version "2.1.21"'), "template pins Kotlin 2.1.21");
  assert(
    read("template/gradle/wrapper/gradle-wrapper.properties").includes("gradle-8.11.1-bin.zip"),
    "template pins Gradle 8.11.1",
  );
  const appBuild = read("template/app/build.gradle.kts.tmpl");
  assert(appBuild.includes("project(\":android-runtime\")"), "template consumes packages/android-runtime");
  assert(appBuild.includes("abiFilters"), "template applies abiFilters");
  const manifest = read("template/app/src/main/AndroidManifest.xml.tmpl");
  assert(manifest.includes("{{PERMISSIONS}}"), "template hydrates permissions");
  assert(manifest.includes("{{COMPONENTS}}"), "template hydrates capability components");
  const productPattern = /\b(IMAP|SMTP|MIME|xterm|PTY|SSH|threads?|draft)\b/i;
  const templateFiles = [];
  walk(join(root, "template"), templateFiles);
  const cliRuntimeFiles = files.filter(
    (file) => file.startsWith("packages/cli/src/") && /\.(ts|js)$/.test(file),
  );
  const offenders = [...templateFiles, ...cliRuntimeFiles].filter((file) => {
    const absolute = join(root, file);
    return /\.(ts|js|kts|xml|md|txt|pro|properties)$/.test(file) && productPattern.test(readFileSync(absolute, "utf8"));
  });
  assert(offenders.length === 0, `CLI/template remain product-neutral (${offenders.join(", ") || "clean"})`);
}

function checkNoticeProcess() {
  assert(existsSync(join(root, "NOTICE.md")), "NOTICE.md exists");
  const notice = read("NOTICE.md");
  assert(/SPDX-License-Identifier:\s*MIT/.test(notice), "NOTICE.md carries SPDX MIT");
  assert(/androidx\.webkit/.test(notice) && /Apache-2\.0/.test(notice), "NOTICE.md records AndroidX/Apache-2.0");
  assert(/JUnit 4/.test(notice) && /test-only/i.test(notice), "NOTICE.md keeps the JUnit test-only exception honest");
  const licenses = read("docs/licenses.md");
  assert(/release NOTICE/i.test(licenses), "docs/licenses.md documents the release NOTICE process");
  assert(/JUnit 4/.test(licenses) && /EPL-1\.0/.test(licenses), "docs/licenses.md records the test-only JUnit license");
}

function checkReleaseScaffolding() {
  const path = ".github/workflows/release.yml";
  assert(existsSync(join(root, path)), "release workflow exists");
  const workflow = read(path);
  assert(/tags:\s*\n\s*-\s*["']v\*["']/.test(workflow), "release workflow is tag-only (v*)");
  assert(!/^\s*branches:/m.test(workflow), "release workflow declares no branch trigger");
  assert(/environment:\s*release/.test(workflow), "release workflow uses the protected release environment");
  for (const secret of [
    "ANDROID_KEYSTORE_B64",
    "ANDROID_KEYSTORE_PASSWORD",
    "ANDROID_KEY_ALIAS",
    "ANDROID_KEY_PASSWORD",
  ]) {
    assert(workflow.includes(`secrets.${secret}`), `release workflow references ${secret} by name`);
  }
  assert(/GITHUB_REF_TYPE/.test(workflow), "release workflow guards on GITHUB_REF_TYPE=tag");
  assert(!/npm\s+publish/.test(workflow), "release workflow does not publish npm");
  assert(!/git\s+tag/.test(workflow), "release workflow does not create a tag");
  const uses = [...workflow.matchAll(/^\s*uses:\s*(\S+)/gm)].map((match) => match[1]);
  const unpinned = uses.filter((value) => !/@[0-9a-f]{40}$/.test(value));
  assert(uses.length > 0 && unpinned.length === 0, `release actions are pinned by SHA (${unpinned.join(", ") || "all pinned"})`);
}

function checkCliSmoke() {
  const bin = join(root, "packages", "cli", "bin", "sure-apk.mjs");
  assert(existsSync(bin), "sure-apk bin exists after build");
  const directory = mkdtempSync(join(tmpdir(), "sure-apk-verify-"));
  const invoke = (args) => {
    const result = spawnSync(process.execPath, [bin, ...args], {
      cwd: directory,
      encoding: "utf8",
      env: process.env,
      shell: false,
      timeout: 120_000,
    });
    assert(result.status === 0, `sure-apk ${args.join(" ")} exited ${result.status}: ${result.stderr}`);
  };
  try {
    invoke(["init"]);
    invoke(["version", "--check"]);
    invoke(["build", "--check"]);
    invoke(["build", "--dry-run"]);
    const plan = JSON.parse(readFileSync(join(directory, ".sure-apk", "build", "sure-apk-build-plan.json"), "utf8"));
    assert(plan.versionCode === 1000, "CLI dry-run derives versionCode 1000 from 0.1.0");
    assert(plan.permissions.length === 0, "base fixture declares no permissions");
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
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
checkVersionConsistency();
checkRegressionContracts();
checkSpdx(files);
checkIpv4(files);
checkProductNeutrality(files);
checkHtmlSinks(files);
checkNoLocalFileUrl(files);
checkWorkflowPins();
checkPinnedToolchain();
checkSchemaContract();
checkCliPackage();
checkTemplateContract();
checkNoticeProcess();
checkReleaseScaffolding();

run(process.platform === "win32" ? "npm.cmd" : "npm", ["run", "build"]);
run(process.platform === "win32" ? "npm.cmd" : "npm", ["test"]);
run(process.platform === "win32" ? "npm.cmd" : "npm", ["run", "lint"]);
checkCliSmoke();
checkGradleSdk();

console.log(`\n${checks.length} checks passed, ${failures.length} failed`);
if (failures.length > 0) {
  for (const failure of failures) console.error(`- ${failure}`);
  process.exit(1);
}
