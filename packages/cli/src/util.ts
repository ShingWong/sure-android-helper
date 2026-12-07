// SPDX-License-Identifier: MIT
// Filesystem, JSON, hashing, and process helpers shared by the sure-apk CLI.

import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

import { CliError, fail } from "./errors.js";

export function readJson(path: string): unknown {
  let text: string;
  try {
    text = readFileSync(path, "utf8");
  } catch (error) {
    fail("E_ANDROID_CLI_IO", `cannot read ${path}: ${(error as Error).message}`);
  }
  try {
    return JSON.parse(text) as unknown;
  } catch (error) {
    fail("E_ANDROID_MANIFEST_INVALID", `${path} is not valid JSON: ${(error as Error).message}`);
  }
}

export function writeJson(path: string, value: unknown): void {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`);
}

export function writeText(path: string, value: string): void {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, value);
}

export function sha256File(path: string): string {
  return createHash("sha256").update(readFileSync(path)).digest("hex");
}

export function fileSize(path: string): number {
  try {
    return statSync(path).size;
  } catch (error) {
    fail("E_ANDROID_CLI_IO", `cannot stat ${path}: ${(error as Error).message}`);
  }
}

export function makeTempDir(prefix: string): string {
  mkdirSync(tmpdir(), { recursive: true });
  return mkdtempSync(join(tmpdir(), prefix));
}

export function writeSecretFile(path: string, bytes: Buffer): void {
  writeFileSync(path, bytes, { mode: 0o600 });
  chmodSync(path, 0o600);
}

export function removeTree(path: string): void {
  rmSync(path, { recursive: true, force: true });
}

export function copyFile(source: string, target: string): void {
  mkdirSync(dirname(target), { recursive: true });
  copyFileSync(source, target);
}

export interface WalkEntry {
  readonly absolute: string;
  readonly relative: string;
}

/** Recursively list regular files, skipping symlinks. */
export function walkFiles(root: string): WalkEntry[] {
  if (!existsSync(root)) fail("E_ANDROID_CLI_IO", `directory does not exist: ${root}`);
  const output: WalkEntry[] = [];
  function visit(directory: string): void {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      const absolute = join(directory, entry.name);
      if (entry.isSymbolicLink()) {
        fail("E_ANDROID_CLI_IO", `symlinks are not allowed in build inputs: ${absolute}`);
      }
      if (entry.isDirectory()) visit(absolute);
      else if (entry.isFile()) {
        output.push({ absolute, relative: relative(root, absolute).split(sep).join("/") });
      }
    }
  }
  visit(root);
  output.sort((left, right) => left.relative.localeCompare(right.relative));
  return output;
}

export function copyTree(source: string, target: string): WalkEntry[] {
  const entries = walkFiles(source);
  for (const entry of entries) copyFile(entry.absolute, join(target, entry.relative));
  return entries;
}

/** Resolve a manifest-relative path and reject absolute paths or escapes. */
export function resolveInside(base: string, value: string): string {
  if (isAbsolute(value)) fail("E_ANDROID_MANIFEST_INVALID", `path must be relative: ${value}`);
  const normalized = value.replaceAll("\\", "/");
  if (normalized.split("/").some((part) => part === "..")) {
    fail("E_ANDROID_MANIFEST_INVALID", `path must not contain '..': ${value}`);
  }
  const root = resolve(base);
  const absolute = resolve(root, normalized);
  if (absolute !== root && !absolute.startsWith(`${root}${sep}`)) {
    fail("E_ANDROID_MANIFEST_INVALID", `path escapes the manifest directory: ${value}`);
  }
  return absolute;
}

export function executableExists(path: string): boolean {
  try {
    return statSync(path).isFile();
  } catch {
    return false;
  }
}

export interface ToolResult {
  readonly status: number;
  readonly stdout: string;
  readonly stderr: string;
}

export function runTool(
  command: string,
  args: readonly string[],
  options: { readonly cwd?: string; readonly env?: NodeJS.ProcessEnv } = {},
): ToolResult {
  const result = spawnSync(command, args, {
    cwd: options.cwd,
    env: options.env ?? process.env,
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
    shell: false,
    timeout: 20 * 60 * 1000,
  });
  if (result.error !== undefined) {
    fail("E_ANDROID_CLI_IO", `cannot run ${basename(command)}: ${result.error.message}`);
  }
  return {
    status: result.status ?? 1,
    stdout: result.stdout ?? "",
    stderr: result.stderr ?? "",
  };
}

/** Find a build tool from an explicit override, the Android SDK, or PATH. */
export function findAndroidTool(name: string, env: NodeJS.ProcessEnv = process.env): string | undefined {
  const override = env[`SURE_APK_${name.toUpperCase().replaceAll("-", "_")}`];
  if (override !== undefined && override.length > 0 && executableExists(override)) return override;
  const sdk = env["ANDROID_HOME"] ?? env["ANDROID_SDK_ROOT"];
  if (sdk !== undefined && sdk.length > 0) {
    const buildTools = join(sdk, "build-tools");
    if (existsSync(buildTools)) {
      const versions = readdirSync(buildTools, { withFileTypes: true })
        .filter((entry) => entry.isDirectory())
        .map((entry) => entry.name)
        .sort((left, right) => right.localeCompare(left, undefined, { numeric: true }));
      for (const version of versions) {
        const candidate = join(buildTools, version, name);
        if (executableExists(candidate)) return candidate;
      }
    }
  }
  const path = env["PATH"] ?? "";
  for (const directory of path.split(":")) {
    if (directory.length === 0) continue;
    const candidate = join(directory, name);
    if (executableExists(candidate)) return candidate;
  }
  return undefined;
}

export function packageRoot(): string {
  return resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");
}

/** Walk upward until a repository/package root containing `marker` is found. */
export function findUp(start: string, marker: string): string | undefined {
  let current = resolve(start);
  for (;;) {
    if (existsSync(join(current, marker))) return current;
    const parent = dirname(current);
    if (parent === current) return undefined;
    current = parent;
  }
}

export function isCliError(error: unknown): error is CliError {
  return error instanceof CliError;
}
