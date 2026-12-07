// SPDX-License-Identifier: MIT

import assert from "node:assert/strict";
import { test } from "node:test";

import { SureAndroidBridge } from "../src/bridge.js";
import { BridgeError } from "../src/errors.js";
import { MockNative } from "./mock-native.js";

test("handshake negotiates binary mode and server limits", async () => {
  const mock = new MockNative({ binarySupported: true, maxFrameBytes: 32_768, maxChunkBytes: 16_384 });
  const bridge = new SureAndroidBridge(mock, { maxFrameBytes: 65_536 });
  const hello = await bridge.connect();
  assert.equal(hello.protocol, 1);
  assert.equal(hello.binarySupported, true);
  assert.equal(bridge.binaryMode, true);
  assert.equal(bridge.maxFrameBytes, 32_768);
  assert.equal(bridge.maxChunkBytes, 16_384);
  assert.equal(bridge.creditWindowBytes, 256 * 1024);
  assert.equal(hello.webviewVersion, "133.0");
  assert.ok(hello.capabilities.includes("bridge"));
  assert.equal(mock.helloCalls, 1);
  assert.equal((await bridge.connect()).webviewVersion, "133.0");
  assert.equal(mock.helloCalls, 1);
});

test("handshake falls back to base64 when the provider lacks binary messages", async () => {
  const mock = new MockNative({ binarySupported: false });
  const bridge = new SureAndroidBridge(mock);
  const hello = await bridge.connect();
  assert.equal(hello.binarySupported, false);
  assert.equal(bridge.binaryMode, false);
});

test("client can force base64 even when native supports binary", async () => {
  const mock = new MockNative({ binarySupported: true });
  const bridge = new SureAndroidBridge(mock, { binary: "never" });
  const hello = await bridge.connect();
  assert.equal(hello.binarySupported, false);
  assert.equal(bridge.binaryMode, false);
});

test("handshake clamps chunk size to the credit window", async () => {
  const mock = new MockNative({ maxChunkBytes: 65_536, creditWindowBytes: 4_096 });
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  assert.equal(bridge.creditWindowBytes, 4_096);
  assert.equal(bridge.maxChunkBytes, 4_096);
});

test("handshake rejects an unknown protocol version", async () => {
  const mock = new MockNative({ protocol: 2 });
  const bridge = new SureAndroidBridge(mock);
  await assert.rejects(
    bridge.connect(),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_PROTOCOL",
  );
});

test("handshake timeout is a stable bridge timeout", async () => {
  const mock = new MockNative({ holdHello: true });
  const bridge = new SureAndroidBridge(mock, { handshakeTimeoutMs: 20, requestTimeoutMs: 20 });
  await assert.rejects(
    bridge.connect(),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_TIMEOUT",
  );
});
