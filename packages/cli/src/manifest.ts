// SPDX-License-Identifier: MIT
// Thin Android adapter over the shared @shing.wong/sure-wasm-helper release
// manifest shape: { version, released?, assets: { "<key>": { url, sha256,
// size, build?, builtAt?, ...extensions } } }. Android metadata is additive, so
// existing desktop installers that select an exact platform key ignore the
// "android-apk" entry.

import { basename } from "node:path";

import { fail } from "./errors.js";
import { writeJson } from "./util.js";

export interface AndroidApkAsset {
  readonly url: string;
  readonly sha256: string;
  readonly size: number;
  readonly build: string;
  readonly builtAt: string;
  readonly versionCode: number;
  readonly versionName: string;
  readonly minSdk: number;
  readonly targetSdk: number;
  readonly abi: readonly string[];
  readonly signerSha256: string | null;
}

export interface ReleaseManifest {
  readonly version: string;
  readonly released?: string;
  readonly assets: Record<string, Record<string, unknown>>;
}

export interface AndroidFragmentOptions {
  readonly sha256: string;
  readonly size: number;
  readonly versionCode: number;
  readonly versionName: string;
  readonly minSdk: number;
  readonly targetSdk: number;
  readonly abi: readonly string[];
  readonly signerSha256: string | null;
  readonly version: string;
  readonly released?: string;
  readonly tag?: string;
  readonly repo?: string;
  readonly url?: string;
  readonly assetName?: string;
  readonly out?: string;
  readonly allowLoopback?: boolean;
}

const SHA256_PATTERN = /^[0-9a-f]{64}$/;
const VERSION_PATTERN = /^[A-Za-z0-9._+-]+$/;
const REPO_PATTERN = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;
const TAG_PATTERN = /^[A-Za-z0-9._+-]+$/;
const ASSET_NAME_PATTERN = /^[A-Za-z0-9._-]+$/;
const CONTROL_CHARS = /[\u0000-\u001f\u007f]/;

function assertUrl(value: string, allowLoopback: boolean, where: string): void {
  if (value.length === 0 || CONTROL_CHARS.test(value) || /\s/.test(value)) {
    fail("E_ANDROID_MANIFEST_INVALID", `${where} must not contain whitespace or control characters`);
  }
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    fail("E_ANDROID_MANIFEST_INVALID", `${where} is not a valid URL`);
  }
  if (url.protocol === "https:") return;
  if (allowLoopback && url.protocol === "http:" && url.hostname === "localhost") return;
  fail(
    "E_ANDROID_MANIFEST_INVALID",
    `${where} must use https://${allowLoopback ? " (or http://localhost in tests)" : ""}`,
  );
}

function assertTimestamp(value: string, where: string): void {
  if (Number.isNaN(Date.parse(value))) {
    fail("E_ANDROID_MANIFEST_INVALID", `${where} is not an ISO timestamp`);
  }
}

function assertVersion(value: string, where: string): void {
  if (!VERSION_PATTERN.test(value)) fail("E_ANDROID_MANIFEST_INVALID", `${where} is not a safe version`);
}

function assertTag(value: string): void {
  if (!TAG_PATTERN.test(value) || value.startsWith("-") || value.includes("..")) {
    fail("E_ANDROID_MANIFEST_INVALID", `tag is not safe: '${value}'`);
  }
}

function assertRepo(value: string): void {
  if (!REPO_PATTERN.test(value) || value.split("/").some((part) => part === "." || part === "..")) {
    fail("E_ANDROID_MANIFEST_INVALID", `repo must be owner/repo, got '${value}'`);
  }
}

export function buildAndroidFragment(options: AndroidFragmentOptions): ReleaseManifest {
  assertVersion(options.version, "version");
  assertVersion(options.versionName, "versionName");
  if (!SHA256_PATTERN.test(options.sha256)) {
    fail("E_ANDROID_MANIFEST_INVALID", "sha256 must be 64 lowercase hex characters");
  }
  if (!Number.isSafeInteger(options.size) || options.size <= 0) {
    fail("E_ANDROID_MANIFEST_INVALID", "size must be a positive integer");
  }
  if (!Number.isSafeInteger(options.versionCode) || options.versionCode <= 0) {
    fail("E_ANDROID_MANIFEST_INVALID", "versionCode must be a positive integer");
  }
  if (!Number.isSafeInteger(options.minSdk) || options.minSdk < 29) {
    fail("E_ANDROID_MANIFEST_INVALID", "minSdk must be an integer >= 29");
  }
  if (!Number.isSafeInteger(options.targetSdk) || options.targetSdk < options.minSdk) {
    fail("E_ANDROID_MANIFEST_INVALID", "targetSdk must be an integer >= minSdk");
  }
  if (options.abi.length === 0 || options.abi.some((abi) => abi !== "arm64-v8a" && abi !== "x86_64")) {
    fail("E_ANDROID_MANIFEST_INVALID", "abi must contain arm64-v8a and/or x86_64");
  }
  if (options.signerSha256 !== null && !SHA256_PATTERN.test(options.signerSha256)) {
    fail("E_ANDROID_MANIFEST_INVALID", "signerSha256 must be 64 lowercase hex characters or null");
  }

  let url = options.url;
  if (url === undefined) {
    if (options.repo === undefined || options.tag === undefined) {
      fail("E_ANDROID_MANIFEST_INVALID", "need --url or both --repo and --tag");
    }
    assertRepo(options.repo);
    assertTag(options.tag);
    const assetName = options.assetName ?? `app-${options.versionCode}.apk`;
    if (!ASSET_NAME_PATTERN.test(assetName)) {
      fail("E_ANDROID_MANIFEST_INVALID", `assetName is not safe: '${assetName}'`);
    }
    url = `https://github.com/${options.repo}/releases/download/${options.tag}/${assetName}`;
  }
  assertUrl(url, options.allowLoopback === true, "asset url");

  const released = options.released ?? new Date().toISOString();
  assertTimestamp(released, "released");
  const builtAt = released;

  const asset: AndroidApkAsset = {
    url,
    sha256: options.sha256,
    size: options.size,
    build: options.versionCode.toString(16),
    builtAt,
    versionCode: options.versionCode,
    versionName: options.versionName,
    minSdk: options.minSdk,
    targetSdk: options.targetSdk,
    abi: [...options.abi],
    signerSha256: options.signerSha256,
  };

  const manifest: ReleaseManifest = {
    version: options.version,
    released,
    assets: { "android-apk": { ...asset } },
  };
  if (options.out !== undefined) writeJson(options.out, manifest);
  return manifest;
}

function validateGenericAsset(asset: unknown, key: string, allowLoopback: boolean): void {
  if (asset === null || typeof asset !== "object" || Array.isArray(asset)) {
    fail("E_ANDROID_MANIFEST_INVALID", `asset '${key}' must be an object`);
  }
  const record = asset as Record<string, unknown>;
  if (typeof record["url"] !== "string") fail("E_ANDROID_MANIFEST_INVALID", `asset '${key}' has no url`);
  assertUrl(record["url"], allowLoopback, `asset '${key}' url`);
  if (typeof record["sha256"] !== "string" || !SHA256_PATTERN.test(record["sha256"])) {
    fail("E_ANDROID_MANIFEST_INVALID", `asset '${key}' sha256 must be 64 lowercase hex characters`);
  }
  if (record["size"] !== undefined && (!Number.isSafeInteger(record["size"]) || (record["size"] as number) <= 0)) {
    fail("E_ANDROID_MANIFEST_INVALID", `asset '${key}' size must be a positive integer`);
  }
  if (record["builtAt"] !== undefined && typeof record["builtAt"] === "string") {
    assertTimestamp(record["builtAt"], `asset '${key}' builtAt`);
  }
}

function validateAndroidAsset(asset: unknown, allowLoopback: boolean): void {
  validateGenericAsset(asset, "android-apk", allowLoopback);
  const record = asset as Record<string, unknown>;
  for (const field of ["versionCode", "minSdk", "targetSdk"]) {
    if (!Number.isSafeInteger(record[field]) || (record[field] as number) <= 0) {
      fail("E_ANDROID_MANIFEST_INVALID", `android-apk.${field} must be a positive integer`);
    }
  }
  if (typeof record["versionName"] !== "string") {
    fail("E_ANDROID_MANIFEST_INVALID", "android-apk.versionName is required");
  }
  if (!Array.isArray(record["abi"]) || record["abi"].length === 0) {
    fail("E_ANDROID_MANIFEST_INVALID", "android-apk.abi must be a non-empty array");
  }
  const signer = record["signerSha256"];
  if (signer !== null && (typeof signer !== "string" || !SHA256_PATTERN.test(signer))) {
    fail("E_ANDROID_MANIFEST_INVALID", "android-apk.signerSha256 must be 64 lowercase hex characters or null");
  }
}

export interface MergeOptions {
  readonly allowLoopback?: boolean;
}

export function mergeReleaseManifests(
  fragments: readonly ReleaseManifest[],
  options: MergeOptions = {},
): ReleaseManifest {
  if (fragments.length === 0) fail("E_ANDROID_MANIFEST_INVALID", "no manifest fragments supplied");
  const allowLoopback = options.allowLoopback === true;
  let version = "";
  let released = "";
  const assets: Record<string, Record<string, unknown>> = {};

  for (const [index, fragment] of fragments.entries()) {
    if (typeof fragment.version !== "string" || fragment.version.length === 0) {
      fail("E_ANDROID_MANIFEST_INVALID", `fragment ${index + 1} has no version`);
    }
    assertVersion(fragment.version, `fragment ${index + 1} version`);
    if (version === "") version = fragment.version;
    else if (fragment.version !== version) {
      fail("E_ANDROID_MANIFEST_INVALID", `fragment ${index + 1} is ${fragment.version}, expected ${version}`);
    }
    if (fragment.released !== undefined) {
      assertTimestamp(fragment.released, `fragment ${index + 1} released`);
      if (fragment.released > released) released = fragment.released;
    }
    if (fragment.assets === null || typeof fragment.assets !== "object" || Array.isArray(fragment.assets)) {
      fail("E_ANDROID_MANIFEST_INVALID", `fragment ${index + 1} has no assets`);
    }
    for (const [key, asset] of Object.entries(fragment.assets)) {
      if (key.length === 0) fail("E_ANDROID_MANIFEST_INVALID", `fragment ${index + 1} has an empty asset key`);
      if (Object.prototype.hasOwnProperty.call(assets, key)) {
        fail("E_ANDROID_MANIFEST_INVALID", `duplicate asset key '${key}' across fragments`);
      }
      if (key === "android-apk") validateAndroidAsset(asset, allowLoopback);
      else validateGenericAsset(asset, key, allowLoopback);
      assets[key] = asset;
    }
  }

  if (Object.keys(assets).length === 0) fail("E_ANDROID_MANIFEST_INVALID", "no assets in the supplied fragments");
  return released === "" ? { version, assets } : { version, released, assets };
}

export function findAsset(manifest: ReleaseManifest, key: string): Record<string, unknown> | undefined {
  return manifest.assets[key];
}

export function assetNameFor(apkPath: string, versionCode: number): string {
  const base = basename(apkPath).replace(/[^A-Za-z0-9._-]/g, "-");
  return `${base.replace(/\.apk$/i, "")}-${versionCode}.apk`;
}
