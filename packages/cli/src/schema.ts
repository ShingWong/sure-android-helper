// SPDX-License-Identifier: MIT
// Zero-dependency validator for schema/sure-apk.schema.json. The schema file is
// the canonical contract; this module implements the JSON Schema keywords the
// contract uses and adds a small number of cross-field Android invariants.

import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";

import { fail } from "./errors.js";
import { findUp, packageRoot, readJson } from "./util.js";

export const CAPABILITIES = [
  "keystore",
  "sqlite",
  "tcp-tls",
  "dns",
  "http",
  "foreground-service",
  "updater",
] as const;

export type Capability = (typeof CAPABILITIES)[number];

export const ABI_FILTERS = ["arm64-v8a", "x86_64"] as const;

export type AbiFilter = (typeof ABI_FILTERS)[number];

export type VersionCodeFormula = "semver-monotonic";

export type FlagSecurePolicy = "sensitive" | "none";

export type FgsType = "specialUse" | null;

export interface SureApkManifest {
  readonly appName: string;
  readonly appId: string;
  readonly versionSource: string;
  readonly versionCodeFormula: VersionCodeFormula;
  readonly assetsDir: string;
  readonly requiredAssets: readonly string[];
  readonly icon?: string;
  readonly minSdk: number;
  readonly compileSdk: number;
  readonly targetSdk: number;
  readonly abiFilters: readonly AbiFilter[];
  readonly capabilities: readonly Capability[];
  readonly fgsType: FgsType;
  readonly flagSecure: FlagSecurePolicy;
  readonly updateUrl?: string;
  readonly plugins: readonly string[];
}

interface JsonSchema {
  readonly [key: string]: unknown;
}

interface ValidationError {
  readonly path: string;
  readonly message: string;
}

let cachedSchema: JsonSchema | undefined;

export function schemaPath(): string {
  const candidates = [
    join(packageRoot(), "schema", "sure-apk.schema.json"),
    join(findUp(packageRoot(), "schema/sure-apk.schema.json") ?? "", "schema", "sure-apk.schema.json"),
  ];
  for (const candidate of candidates) {
    if (candidate.length > 0 && existsSync(candidate)) return candidate;
  }
  return fail("E_ANDROID_MANIFEST_INVALID", "cannot locate schema/sure-apk.schema.json");
}

export function loadSchema(): JsonSchema {
  if (cachedSchema !== undefined) return cachedSchema;
  const path = schemaPath();
  const parsed = readJson(path);
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
    fail("E_ANDROID_MANIFEST_INVALID", `${path} is not a JSON object schema`);
  }
  cachedSchema = parsed as JsonSchema;
  return cachedSchema;
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function resolvePointer(root: JsonSchema, reference: string): JsonSchema {
  if (!reference.startsWith("#/")) {
    fail("E_ANDROID_MANIFEST_INVALID", `unsupported schema reference: ${reference}`);
  }
  let current: unknown = root;
  for (const raw of reference.slice(2).split("/")) {
    const key = raw.replaceAll("~1", "/").replaceAll("~0", "~");
    if (!isObject(current) || !(key in current)) {
      fail("E_ANDROID_MANIFEST_INVALID", `unresolved schema reference: ${reference}`);
    }
    current = current[key];
  }
  if (!isObject(current)) fail("E_ANDROID_MANIFEST_INVALID", `schema reference is not an object: ${reference}`);
  return current;
}

function typeOf(value: unknown): string {
  if (value === null) return "null";
  if (Array.isArray(value)) return "array";
  if (Number.isInteger(value)) return "integer";
  return typeof value;
}

function matchesType(value: unknown, expected: string): boolean {
  const actual = typeOf(value);
  if (expected === "number") return actual === "number" || actual === "integer";
  return actual === expected;
}

function jsonEqual(left: unknown, right: unknown): boolean {
  return JSON.stringify(left) === JSON.stringify(right);
}

function validateNode(
  value: unknown,
  schema: JsonSchema,
  root: JsonSchema,
  path: string,
  errors: ValidationError[],
): void {
  if (typeof schema["$ref"] === "string") {
    validateNode(value, resolvePointer(root, schema["$ref"]), root, path, errors);
    return;
  }

  if (schema["type"] !== undefined) {
    const raw = schema["type"];
    const expected = Array.isArray(raw) ? raw.filter((item): item is string => typeof item === "string") : [];
    if (typeof raw === "string") expected.push(raw);
    if (expected.length > 0 && !expected.some((item) => matchesType(value, item))) {
      errors.push({ path, message: `expected ${expected.join(" or ")}, got ${typeOf(value)}` });
      return;
    }
  }

  if (Array.isArray(schema["enum"]) && !schema["enum"].some((item) => jsonEqual(value, item))) {
    errors.push({ path, message: `must be one of ${schema["enum"].map((item) => JSON.stringify(item)).join(", ")}` });
  }
  if (schema["const"] !== undefined && !jsonEqual(value, schema["const"])) {
    errors.push({ path, message: `must equal ${JSON.stringify(schema["const"])}` });
  }

  if (typeof value === "string") {
    const minLength = schema["minLength"];
    const maxLength = schema["maxLength"];
    const pattern = schema["pattern"];
    if (typeof minLength === "number" && [...value].length < minLength) {
      errors.push({ path, message: `must be at least ${minLength} characters` });
    }
    if (typeof maxLength === "number" && [...value].length > maxLength) {
      errors.push({ path, message: `must be at most ${maxLength} characters` });
    }
    if (typeof pattern === "string" && !new RegExp(pattern, "u").test(value)) {
      errors.push({ path, message: `does not match ${pattern}` });
    }
  }

  if (typeof value === "number") {
    const minimum = schema["minimum"];
    const maximum = schema["maximum"];
    if (typeof minimum === "number" && value < minimum) errors.push({ path, message: `must be >= ${minimum}` });
    if (typeof maximum === "number" && value > maximum) errors.push({ path, message: `must be <= ${maximum}` });
  }

  if (Array.isArray(value)) {
    const minItems = schema["minItems"];
    const maxItems = schema["maxItems"];
    if (typeof minItems === "number" && value.length < minItems) {
      errors.push({ path, message: `must contain at least ${minItems} item(s)` });
    }
    if (typeof maxItems === "number" && value.length > maxItems) {
      errors.push({ path, message: `must contain at most ${maxItems} item(s)` });
    }
    if (schema["uniqueItems"] === true) {
      for (let index = 0; index < value.length; index += 1) {
        for (let other = index + 1; other < value.length; other += 1) {
          if (jsonEqual(value[index], value[other])) {
            errors.push({ path: `${path}/${index}`, message: "duplicate array item" });
          }
        }
      }
    }
    if (isObject(schema["items"])) {
      value.forEach((item, index) => validateNode(item, schema["items"] as JsonSchema, root, `${path}/${index}`, errors));
    }
  }

  if (isObject(value)) {
    const properties = isObject(schema["properties"]) ? schema["properties"] : {};
    const required = Array.isArray(schema["required"])
      ? schema["required"].filter((item): item is string => typeof item === "string")
      : [];
    for (const key of required) {
      if (!(key in value)) errors.push({ path: `${path}/${key}`, message: "is required" });
    }
    for (const [key, child] of Object.entries(value)) {
      const childSchema = properties[key];
      if (isObject(childSchema)) {
        validateNode(child, childSchema, root, `${path}/${key}`, errors);
      } else if (schema["additionalProperties"] === false) {
        errors.push({ path: `${path}/${key}`, message: "is not allowed by the schema" });
      }
    }
  }
}

export function validateAgainstSchema(value: unknown): ValidationError[] {
  const root = loadSchema();
  const errors: ValidationError[] = [];
  validateNode(value, root, root, "", errors);
  return errors;
}

function safeRelative(value: string): boolean {
  return !value.startsWith("/") && !value.split("/").some((part) => part === "..");
}

function semanticErrors(manifest: Record<string, unknown>): ValidationError[] {
  const errors: ValidationError[] = [];
  const minSdk = manifest["minSdk"];
  const compileSdk = manifest["compileSdk"];
  const targetSdk = manifest["targetSdk"];
  if (typeof minSdk === "number" && typeof targetSdk === "number" && minSdk > targetSdk) {
    errors.push({ path: "/minSdk", message: "must not be greater than targetSdk" });
  }
  if (typeof compileSdk === "number" && typeof targetSdk === "number" && compileSdk < targetSdk) {
    errors.push({ path: "/compileSdk", message: "must be greater than or equal to targetSdk" });
  }

  for (const field of ["versionSource", "assetsDir", "icon"] as const) {
    const value = manifest[field];
    if (typeof value === "string" && !safeRelative(value)) {
      errors.push({ path: `/${field}`, message: "must be a relative path without '..'" });
    }
  }
  const requiredAssets = manifest["requiredAssets"];
  if (Array.isArray(requiredAssets)) {
    requiredAssets.forEach((value, index) => {
      if (typeof value === "string" && !safeRelative(value)) {
        errors.push({ path: `/requiredAssets/${index}`, message: "must be a relative path without '..'" });
      }
    });
  }

  const icon = manifest["icon"];
  if (typeof icon === "string" && !/\.(png|webp)$/i.test(icon)) {
    errors.push({ path: "/icon", message: "must be a .png or .webp file" });
  }

  const capabilities = Array.isArray(manifest["capabilities"]) ? manifest["capabilities"] : [];
  const hasFgs = capabilities.includes("foreground-service");
  const fgsType = manifest["fgsType"];
  if (hasFgs && fgsType !== "specialUse") {
    errors.push({ path: "/fgsType", message: "must be 'specialUse' when foreground-service is enabled" });
  }
  if (!hasFgs && fgsType === "specialUse") {
    errors.push({ path: "/fgsType", message: "requires the foreground-service capability" });
  }

  const abiFilters = Array.isArray(manifest["abiFilters"]) ? manifest["abiFilters"] : [];
  if (abiFilters.includes("armeabi-v7a")) {
    errors.push({ path: "/abiFilters", message: "armeabi-v7a is explicitly excluded" });
  }
  return errors;
}

function formatErrors(source: string, errors: readonly ValidationError[]): string {
  const shown = errors.slice(0, 8).map((error) => `${error.path === "" ? "/" : error.path}: ${error.message}`);
  const extra = errors.length > 8 ? ` (and ${errors.length - 8} more)` : "";
  return `${source}${shown.length > 0 ? `: ${shown.join("; ")}` : ""}${extra}`;
}

/** Validate a parsed manifest object and return a normalized typed view. */
export function normalizeManifest(value: unknown, source = "sure-apk.json"): SureApkManifest {
  if (!isObject(value)) fail("E_ANDROID_MANIFEST_INVALID", `${source}: root must be a JSON object`);
  const errors = validateAgainstSchema(value);
  if (errors.length === 0) errors.push(...semanticErrors(value));
  if (errors.length > 0) fail("E_ANDROID_MANIFEST_INVALID", formatErrors(source, errors));

  const capabilities = value["capabilities"] as Capability[];
  return {
    appName: value["appName"] as string,
    appId: value["appId"] as string,
    versionSource: value["versionSource"] as string,
    versionCodeFormula: value["versionCodeFormula"] as VersionCodeFormula,
    assetsDir: value["assetsDir"] as string,
    requiredAssets: value["requiredAssets"] as string[],
    ...(value["icon"] === undefined ? {} : { icon: value["icon"] as string }),
    minSdk: value["minSdk"] as number,
    compileSdk: value["compileSdk"] as number,
    targetSdk: value["targetSdk"] as number,
    abiFilters: value["abiFilters"] as AbiFilter[],
    capabilities,
    fgsType: (value["fgsType"] ?? null) as FgsType,
    flagSecure: (value["flagSecure"] ?? "none") as FlagSecurePolicy,
    ...(value["updateUrl"] === undefined ? {} : { updateUrl: value["updateUrl"] as string }),
    plugins: (value["plugins"] ?? []) as string[],
  };
}

export function readManifest(path: string): SureApkManifest {
  return normalizeManifest(readJson(path), path);
}

export function schemaText(): string {
  return readFileSync(schemaPath(), "utf8");
}
