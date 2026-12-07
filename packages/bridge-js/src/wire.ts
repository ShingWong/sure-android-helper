// SPDX-License-Identifier: MIT

import { BridgeError } from "./errors.js";

export const BINARY_MAGIC_0 = 0x53; // 'S'
export const BINARY_MAGIC_1 = 0x55; // 'U'
export const BINARY_VERSION = 1;
export const BINARY_TYPE_CHUNK = 1;
export const BINARY_PREFIX_BYTES = 6;
export const MAX_BINARY_HEADER_BYTES = 4096;

export interface BinaryFrame {
  readonly id: number | null;
  readonly port: string;
  readonly handle: string;
  readonly seq: number;
  readonly payload: Uint8Array;
}

/** Copy any ArrayBuffer/view into a standalone Uint8Array. */
export function toUint8Array(value: ArrayBuffer | Uint8Array): Uint8Array {
  if (value instanceof Uint8Array) {
    return new Uint8Array(value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength));
  }
  return new Uint8Array(value.slice(0));
}

export function utf8Encode(text: string): Uint8Array {
  return new TextEncoder().encode(text);
}

export function utf8Decode(bytes: Uint8Array): string {
  return new TextDecoder("utf-8", { fatal: true }).decode(bytes);
}

export function encodeBinaryFrame(frame: BinaryFrame): Uint8Array {
  const header = utf8Encode(
    JSON.stringify({
      ...(frame.id === null ? {} : { id: frame.id }),
      port: frame.port,
      handle: frame.handle,
      seq: frame.seq,
    }),
  );
  if (header.length > MAX_BINARY_HEADER_BYTES) {
    throw new BridgeError("E_ANDROID_FRAME_TOO_LARGE", "binary frame header exceeds 4 KiB");
  }
  const out = new Uint8Array(BINARY_PREFIX_BYTES + header.length + frame.payload.length);
  out[0] = BINARY_MAGIC_0;
  out[1] = BINARY_MAGIC_1;
  out[2] = BINARY_VERSION;
  out[3] = BINARY_TYPE_CHUNK;
  out[4] = (header.length >> 8) & 0xff;
  out[5] = header.length & 0xff;
  out.set(header, BINARY_PREFIX_BYTES);
  out.set(frame.payload, BINARY_PREFIX_BYTES + header.length);
  return out;
}

export function decodeBinaryFrame(bytes: Uint8Array, maxPayloadBytes: number): BinaryFrame {
  if (bytes.length < BINARY_PREFIX_BYTES) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame is shorter than its header");
  }
  if (bytes[0] !== BINARY_MAGIC_0 || bytes[1] !== BINARY_MAGIC_1) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame magic mismatch");
  }
  if (bytes[2] !== BINARY_VERSION) throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "unsupported binary frame version");
  if (bytes[3] !== BINARY_TYPE_CHUNK) throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "unsupported binary frame type");
  const headerLength = ((bytes[4] ?? 0) << 8) | (bytes[5] ?? 0);
  if (headerLength === 0 || headerLength > MAX_BINARY_HEADER_BYTES) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "invalid binary frame header length");
  }
  if (BINARY_PREFIX_BYTES + headerLength > bytes.length) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "truncated binary frame header");
  }
  const payloadLength = bytes.length - BINARY_PREFIX_BYTES - headerLength;
  if (payloadLength > maxPayloadBytes) {
    throw new BridgeError("E_ANDROID_FRAME_TOO_LARGE", `binary frame payload ${payloadLength} exceeds ${maxPayloadBytes}`);
  }
  let header: unknown;
  try {
    header = JSON.parse(utf8Decode(bytes.subarray(BINARY_PREFIX_BYTES, BINARY_PREFIX_BYTES + headerLength)));
  } catch (error) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame header is not UTF-8 JSON", null, error);
  }
  if (typeof header !== "object" || header === null || Array.isArray(header)) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame header must be an object");
  }
  const record = header as Record<string, unknown>;
  const port = record["port"];
  const handle = record["handle"];
  const seq = record["seq"];
  const id = record["id"];
  if (typeof port !== "string" || port.length === 0 || port.length > 128) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame port is invalid");
  }
  if (typeof handle !== "string" || handle.length === 0 || handle.length > 128) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame handle is invalid");
  }
  if (typeof seq !== "number" || !Number.isSafeInteger(seq) || seq < 0) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame sequence is invalid");
  }
  if (id !== undefined && (typeof id !== "number" || !Number.isSafeInteger(id) || id < 0)) {
    throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "binary frame request id is invalid");
  }
  return {
    id: typeof id === "number" ? id : null,
    port,
    handle,
    seq,
    payload: bytes.subarray(BINARY_PREFIX_BYTES + headerLength),
  };
}
