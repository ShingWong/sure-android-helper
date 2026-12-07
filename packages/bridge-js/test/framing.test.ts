// SPDX-License-Identifier: MIT

import assert from "node:assert/strict";
import { test } from "node:test";

import { SureAndroidClient } from "../src/client.js";
import { BridgeError } from "../src/errors.js";
import { encodeBase64 } from "../src/base64.js";
import { chunkBytes, MockNative } from "./mock-native.js";

function tick(): Promise<void> {
  return new Promise((resolve) => setImmediate(resolve));
}

async function opened(binarySupported: boolean): Promise<{ mock: MockNative; client: SureAndroidClient }> {
  const mock = new MockNative({ binarySupported });
  mock.on("tcp", "open", () => ({ handle: "tcp-1" }));
  const client = new SureAndroidClient(mock);
  await client.connect();
  return { mock, client };
}

test("binary mode writes magic-framed chunks with increasing sequence numbers", async () => {
  const { mock, client } = await opened(true);
  const handle = await client.tcp.open({ host: "example.com", port: 443, tls: true });
  const first = chunkBytes(10, 1);
  assert.equal(await handle.write(first), 10);
  assert.equal(mock.chunks.length, 1);
  assert.equal(mock.chunks[0]?.binary, true);
  assert.equal(mock.chunks[0]?.seq, 0);
  assert.deepEqual(mock.chunks[0]?.data, first);
  const second = chunkBytes(3, 9);
  await handle.write(second);
  assert.equal(mock.chunks[1]?.seq, 1);
  assert.deepEqual(mock.chunks[1]?.data, second);
});

test("base64 fallback carries identical bytes through the same Uint8Array API", async () => {
  const { mock, client } = await opened(false);
  const handle = await client.tcp.open({ host: "example.com", port: 443 });
  const bytes = chunkBytes(257, 7);
  assert.equal(await handle.write(bytes), 257);
  assert.equal(mock.chunks.length, 1);
  assert.equal(mock.chunks[0]?.binary, false);
  assert.deepEqual(mock.chunks[0]?.data, bytes);
});

test("native binary data events surface as Uint8Array", async () => {
  const { mock, client } = await opened(true);
  const handle = await client.tcp.open({ host: "example.com", port: 443 });
  const received: Uint8Array[] = [];
  handle.onData((event) => received.push(event.data));
  mock.sendBinary("tcp-1", 5, chunkBytes(4, 2));
  assert.equal(received.length, 1);
  assert.deepEqual(received[0], chunkBytes(4, 2));
});

test("native base64 data events surface as Uint8Array", async () => {
  const { mock, client } = await opened(false);
  const handle = await client.tcp.open({ host: "example.com", port: 443 });
  const received: Uint8Array[] = [];
  handle.onData((event) => received.push(event.data));
  const payload = chunkBytes(5, 3);
  mock.sendEvent("data", "tcp", { handle: "tcp-1", seq: 6, dataBase64: encodeBase64(payload) });
  assert.equal(received.length, 1);
  assert.deepEqual(received[0], payload);
});

test("oversized native binary frames are rejected without dispatch", async () => {
  const mock = new MockNative({ maxFrameBytes: 1_024 });
  const bridge = new SureAndroidClient(mock).bridge;
  await bridge.connect();
  const errors: BridgeError[] = [];
  let dispatched = 0;
  bridge.on("error", (error) => errors.push(error));
  bridge.on("data", () => {
    dispatched += 1;
  });
  mock.sendBinary("tcp-1", 0, chunkBytes(2_048));
  assert.equal(dispatched, 0);
  assert.equal(errors[0]?.code, "E_ANDROID_FRAME_TOO_LARGE");
});

test("oversized native base64 events are rejected without dispatch", async () => {
  const mock = new MockNative({ maxFrameBytes: 1_024 });
  const bridge = new SureAndroidClient(mock).bridge;
  await bridge.connect();
  const errors: BridgeError[] = [];
  bridge.on("error", (error) => errors.push(error));
  mock.sendEvent("data", "tcp", {
    handle: "tcp-1",
    seq: 0,
    dataBase64: encodeBase64(chunkBytes(2_048)),
  });
  assert.equal(errors[0]?.code, "E_ANDROID_FRAME_TOO_LARGE");
});

test("oversized outgoing control frames are rejected before posting", async () => {
  const mock = new MockNative({ maxFrameBytes: 1_024 });
  const bridge = new SureAndroidClient(mock, { maxFrameBytes: 1_024 }).bridge;
  await bridge.connect();
  const postedBefore = mock.posted.length;
  await assert.rejects(
    bridge.request("echo", "big", { text: "x".repeat(3_000) }),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_FRAME_TOO_LARGE",
  );
  assert.equal(mock.posted.length, postedBefore);
});

test("zero credits pause writes until native returns credit", async () => {
  const mock = new MockNative({
    maxFrameBytes: 64,
    maxChunkBytes: 4,
    creditWindowBytes: 8,
    autoCredit: false,
  });
  mock.on("tcp", "open", () => ({ handle: "tcp-1", creditWindowBytes: 8 }));
  const client = new SureAndroidClient(mock);
  const handle = await client.tcp.open({ host: "example.com", port: 443 });
  const write = handle.write(chunkBytes(16));
  await tick();
  assert.equal(mock.chunks.length, 2);
  assert.equal(mock.heldChunkCount, 2);
  mock.releaseChunk();
  await tick();
  assert.equal(mock.chunks.length, 3);
  mock.releaseChunk();
  await tick();
  assert.equal(mock.chunks.length, 4);
  mock.releaseChunk();
  await tick();
  assert.equal(mock.chunks.length, 4);
  mock.releaseChunk();
  assert.equal(await write, 16);
  assert.deepEqual(
    mock.chunks.map((chunk) => chunk.seq),
    [0, 1, 2, 3],
  );
});

test("inbound credit and close are explicit operations", async () => {
  const mock = new MockNative({ binarySupported: false });
  mock.on("tcp", "open", () => ({ handle: "tcp-1" }));
  mock.on("tcp", "credit", () => ({ accepted: true }));
  mock.on("tcp", "close", () => ({ closed: true }));
  const client = new SureAndroidClient(mock);
  const handle = await client.tcp.open({ host: "example.com", port: 443 });
  await handle.credit(4_096);
  const creditRequest = mock.requests.find((request) => request.port === "tcp" && request.op === "credit");
  assert.deepEqual(creditRequest?.params, { handle: "tcp-1", bytes: 4_096 });
  await handle.close();
  assert.equal(handle.isClosed, true);
  await assert.rejects(
    handle.write(chunkBytes(1)),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_TCP_CLOSED",
  );
});

test("stream write aborts while waiting for credit", async () => {
  const mock = new MockNative({
    maxFrameBytes: 64,
    maxChunkBytes: 4,
    creditWindowBytes: 4,
    autoCredit: false,
  });
  mock.on("tcp", "open", () => ({ handle: "tcp-1", creditWindowBytes: 4 }));
  const client = new SureAndroidClient(mock);
  const handle = await client.tcp.open({ host: "example.com", port: 443 });
  const controller = new AbortController();
  const write = handle.write(chunkBytes(16), { signal: controller.signal });
  await tick();
  assert.equal(mock.chunks.length, 1);
  controller.abort();
  await assert.rejects(
    write,
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_CANCELLED",
  );
  client.close();
});
