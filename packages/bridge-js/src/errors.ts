// SPDX-License-Identifier: MIT

/** Stable public bridge error with an `E_ANDROID_*` code. */
export class BridgeError extends Error {
  readonly code: string;
  readonly requestId: number | null;

  constructor(code: string, message: string, requestId: number | null = null, cause?: unknown) {
    super(message, cause === undefined ? undefined : { cause });
    this.name = "BridgeError";
    this.code = code;
    this.requestId = requestId;
  }
}

export function isBridgeError(value: unknown): value is BridgeError {
  return value instanceof BridgeError;
}

export function asBridgeError(value: unknown, fallbackCode = "E_ANDROID_INTERNAL"): BridgeError {
  if (value instanceof BridgeError) return value;
  if (value instanceof Error) return new BridgeError(fallbackCode, value.message, null, value);
  return new BridgeError(fallbackCode, String(value));
}
