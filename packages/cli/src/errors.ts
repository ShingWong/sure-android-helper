// SPDX-License-Identifier: MIT
// Stable CLI error codes. Manifest/schema failures reuse the bridge-contract
// code E_ANDROID_MANIFEST_INVALID; the remaining codes are CLI-local and are
// reported to the ports branch for docs/errors.md.

export type CliErrorCode =
  | "E_ANDROID_MANIFEST_INVALID"
  | "E_ANDROID_CLI_ARG"
  | "E_ANDROID_CLI_IO"
  | "E_ANDROID_SIGNING"
  | "E_ANDROID_VERIFY";

export class CliError extends Error {
  readonly code: CliErrorCode;

  constructor(code: CliErrorCode, message: string) {
    super(`${code}: ${message}`);
    this.name = "CliError";
    this.code = code;
  }
}

export function fail(code: CliErrorCode, message: string): never {
  throw new CliError(code, message);
}

export function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

export function errorCode(error: unknown, fallback: CliErrorCode): CliErrorCode {
  return error instanceof CliError ? error.code : fallback;
}
