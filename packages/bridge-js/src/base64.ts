// SPDX-License-Identifier: MIT

const ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const LOOKUP = (() => {
  const table = new Int16Array(128).fill(-1);
  for (let i = 0; i < ALPHABET.length; i += 1) table[ALPHABET.charCodeAt(i)] = i;
  return table;
})();

/** Encode bytes as standard padded base64 without `btoa` or Node `Buffer`. */
export function encodeBase64(bytes: Uint8Array): string {
  let out = "";
  for (let i = 0; i < bytes.length; i += 3) {
    const b0 = bytes[i] ?? 0;
    const b1 = i + 1 < bytes.length ? (bytes[i + 1] ?? 0) : 0;
    const b2 = i + 2 < bytes.length ? (bytes[i + 2] ?? 0) : 0;
    const triple = (b0 << 16) | (b1 << 8) | b2;
    out += ALPHABET[(triple >> 18) & 63] ?? "";
    out += ALPHABET[(triple >> 12) & 63] ?? "";
    out += i + 1 < bytes.length ? (ALPHABET[(triple >> 6) & 63] ?? "") : "=";
    out += i + 2 < bytes.length ? (ALPHABET[triple & 63] ?? "") : "=";
  }
  return out;
}

/** Decode strict standard base64 (padding optional, no whitespace). */
export function decodeBase64(text: string): Uint8Array {
  if (text.length === 0) return new Uint8Array(0);
  if (text.length % 4 === 1) throw new Error("invalid base64 length");
  let padding = 0;
  if (text.endsWith("==")) padding = 2;
  else if (text.endsWith("=")) padding = 1;
  const dataLength = text.length - padding;
  const out = new Uint8Array(Math.floor((dataLength * 6) / 8));
  let bits = 0;
  let bitCount = 0;
  let index = 0;
  for (let i = 0; i < dataLength; i += 1) {
    const code = text.charCodeAt(i);
    const value = code < 128 ? LOOKUP[code] : -1;
    if (value === undefined || value < 0) throw new Error("invalid base64 character");
    bits = (bits << 6) | value;
    bitCount += 6;
    if (bitCount >= 8) {
      bitCount -= 8;
      out[index] = (bits >> bitCount) & 0xff;
      index += 1;
    }
  }
  if (index !== out.length) throw new Error("invalid base64 payload");
  return out;
}
