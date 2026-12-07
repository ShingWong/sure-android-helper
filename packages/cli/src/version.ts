// SPDX-License-Identifier: MIT
// Single-source versionName and monotonic versionCode derivation.

import { isAbsolute, join, resolve } from "node:path";

import { fail } from "./errors.js";
import type { SureApkManifest, VersionCodeFormula } from "./schema.js";
import { readJson, resolveInside } from "./util.js";

export interface Semver {
  readonly major: number;
  readonly minor: number;
  readonly patch: number;
  readonly prerelease: string;
  readonly build: string;
}

export interface DerivedVersion {
  readonly versionName: string;
  readonly versionCode: number;
  readonly semver: Semver;
}

const SEMVER_PATTERN =
  /^(?:v)?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-((?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*)(?:\.(?:0|[1-9]\d*|\d*[A-Za-z-][0-9A-Za-z-]*))*))?(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$/;

const MAX_VERSION_CODE = 2_100_000_000;
const MAX_VERSION_NAME = 64;

export function parseSemver(value: string): Semver {
  const match = SEMVER_PATTERN.exec(value);
  if (match === null) fail("E_ANDROID_MANIFEST_INVALID", `version '${value}' is not semver MAJOR.MINOR.PATCH`);
  return {
    major: Number(match[1]),
    minor: Number(match[2]),
    patch: Number(match[3]),
    prerelease: match[4] ?? "",
    build: match[5] ?? "",
  };
}

export function formatSemver(semver: Semver): string {
  const core = `${semver.major}.${semver.minor}.${semver.patch}`;
  const pre = semver.prerelease === "" ? "" : `-${semver.prerelease}`;
  const build = semver.build === "" ? "" : `+${semver.build}`;
  return `${core}${pre}${build}`;
}

/** MAJOR.MINOR.PATCH -> a stable, strictly increasing integer code. */
export function deriveVersionCode(semver: Semver, formula: VersionCodeFormula): number {
  if (formula !== "semver-monotonic") {
    fail("E_ANDROID_MANIFEST_INVALID", `unsupported versionCodeFormula '${formula}'`);
  }
  if (semver.major > 2100) {
    fail("E_ANDROID_MANIFEST_INVALID", `major version ${semver.major} is too large for semver-monotonic`);
  }
  const code = semver.major * 1_000_000 + semver.minor * 1_000 + semver.patch;
  if (!Number.isSafeInteger(code) || code <= 0 || code > MAX_VERSION_CODE) {
    fail("E_ANDROID_MANIFEST_INVALID", `derived versionCode ${code} is outside 1..${MAX_VERSION_CODE}`);
  }
  return code;
}

export function readVersionSource(manifestDir: string, relativePath: string): string {
  const source = resolveInside(manifestDir, relativePath);
  const json = readJson(source);
  if (json === null || typeof json !== "object" || Array.isArray(json)) {
    fail("E_ANDROID_MANIFEST_INVALID", `${relativePath}: version source must be a JSON object`);
  }
  const version = (json as Record<string, unknown>)["version"];
  if (typeof version !== "string" || version.length === 0) {
    fail("E_ANDROID_MANIFEST_INVALID", `${relativePath}: version source has no string 'version' field`);
  }
  return version;
}

export function deriveVersion(manifest: SureApkManifest, manifestDir: string): DerivedVersion {
  const versionName = readVersionSource(manifestDir, manifest.versionSource);
  if (versionName.length > MAX_VERSION_NAME) {
    fail("E_ANDROID_MANIFEST_INVALID", `versionName exceeds ${MAX_VERSION_NAME} characters`);
  }
  const semver = parseSemver(versionName);
  return {
    versionName,
    versionCode: deriveVersionCode(semver, manifest.versionCodeFormula),
    semver,
  };
}

/** Read the highest Android versionCode from a release manifest, if present. */
export function versionCodeFromReleaseManifest(value: unknown): number | undefined {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return undefined;
  const assets = (value as Record<string, unknown>)["assets"];
  if (assets === null || typeof assets !== "object" || Array.isArray(assets)) return undefined;
  const codes: number[] = [];
  for (const [key, asset] of Object.entries(assets as Record<string, unknown>)) {
    if (asset === null || typeof asset !== "object" || Array.isArray(asset)) continue;
    const raw = (asset as Record<string, unknown>)["versionCode"];
    if (typeof raw === "number" && Number.isSafeInteger(raw) && raw > 0) codes.push(raw);
    if (key === "android-apk" && typeof raw !== "number") return undefined;
  }
  return codes.length === 0 ? undefined : Math.max(...codes);
}

export function assertMonotonic(versionCode: number, previous: number | undefined, source: string): void {
  if (previous === undefined) return;
  if (!Number.isSafeInteger(previous) || previous <= 0) {
    fail("E_ANDROID_MANIFEST_INVALID", `${source}: previous versionCode is not a positive integer`);
  }
  if (versionCode <= previous) {
    fail(
      "E_ANDROID_MANIFEST_INVALID",
      `versionCode ${versionCode} must be greater than the previous ${previous} from ${source}`,
    );
  }
}

export function previousManifestPath(manifestDir: string, explicit?: string): string {
  if (explicit !== undefined) return isAbsolute(explicit) ? explicit : resolve(manifestDir, explicit);
  return join(manifestDir, "dist", "latest.json");
}
