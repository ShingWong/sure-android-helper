// SPDX-License-Identifier: MIT

import assert from "node:assert/strict";
import { test } from "node:test";

import { decodeBase64, encodeBase64 } from "../src/base64.js";

test("base64 encodes RFC 4648 vectors", () => {
  assert.equal(encodeBase64(new Uint8Array()), "");
  assert.equal(encodeBase64(new TextEncoder().encode("f")), "Zg==");
  assert.equal(encodeBase64(new TextEncoder().encode("fo")), "Zm8=");
  assert.equal(encodeBase64(new TextEncoder().encode("foo")), "Zm9v");
  assert.equal(encodeBase64(new TextEncoder().encode("foobar")), "Zm9vYmFy");
});

test("base64 round-trips every byte value", () => {
  const bytes = new Uint8Array(256);
  for (let i = 0; i < bytes.length; i += 1) bytes[i] = i;
  assert.deepEqual(decodeBase64(encodeBase64(bytes)), bytes);
});

test("base64 rejects malformed input", () => {
  assert.throws(() => decodeBase64("Z"), /invalid base64/);
  assert.throws(() => decodeBase64("Zg$="), /invalid base64/);
  assert.throws(() => decodeBase64("Zm9v="), /invalid base64/);
});
