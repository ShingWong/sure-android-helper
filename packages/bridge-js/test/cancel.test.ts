// SPDX-License-Identifier: MIT

import assert from "node:assert/strict";
import { test } from "node:test";

import { SureAndroidBridge } from "../src/bridge.js";
import { BridgeError } from "../src/errors.js";
import type { JsonValue } from "../src/types.js";
import { MockNative } from "./mock-native.js";

function tick(): Promise<void> {
  return new Promise((resolve) => setImmediate(resolve));
}

function deferred<T>(): { promise: Promise<T>; resolve: (value: T) => void } {
  let resolveValue: (value: T) => void = () => undefined;
  const promise = new Promise<T>((resolve) => {
    resolveValue = resolve;
  });
  return { promise, resolve: resolveValue };
}

test("aborting an in-flight request sends an explicit cancel and rejects", async () => {
  const mock = new MockNative({ maxFrameBytes: 64 * 1024 });
  const holder = deferred<JsonValue>();
  mock.on("dns", "lookup", () => holder.promise);
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  const controller = new AbortController();
  const request = bridge.request("dns", "lookup", { name: "example.com" }, { signal: controller.signal });
  await tick();
  const target = mock.requests[mock.requests.length - 1];
  assert.ok(target !== undefined);
  controller.abort();
  await assert.rejects(
    request,
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_CANCELLED",
  );
  assert.ok(mock.cancelledTargets.includes(target.id));
  const cancel = mock.requests.find((item) => item.port === "bridge" && item.op === "cancel");
  assert.deepEqual(cancel?.params, { target: target.id });
  holder.resolve({ records: [] });
  await Promise.resolve();
});

test("explicit cancel targets the request id and late responses are ignored", async () => {
  const mock = new MockNative();
  const holder = deferred<JsonValue>();
  mock.on("dns", "lookup", () => holder.promise);
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  const request = bridge.request("dns", "lookup", { name: "example.com" });
  await tick();
  const target = mock.requests[mock.requests.length - 1];
  assert.ok(target !== undefined);
  await bridge.cancel(target.id);
  assert.ok(mock.cancelledTargets.includes(target.id));
  await bridge.close();
  holder.resolve({ records: [] });
  await assert.rejects(
    request,
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_CLOSED",
  );
});

test("error envelopes preserve the stable native code and message", async () => {
  const mock = new MockNative();
  mock.on("dns", "lookup", () => new Promise<JsonValue>(() => undefined));
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  const request = bridge.request("dns", "lookup", { name: "example.com" });
  await tick();
  const envelope = mock.requests[mock.requests.length - 1];
  assert.ok(envelope !== undefined);
  mock.respondError(envelope.id, "E_ANDROID_DNS_FAILED", "resolver rejected the query");
  await assert.rejects(
    request,
    (error: unknown) =>
      error instanceof BridgeError &&
      error.code === "E_ANDROID_DNS_FAILED" &&
      error.message === "resolver rejected the query",
  );
});

test("unknown ports fail closed with E_ANDROID_CAPABILITY_DISABLED", async () => {
  const mock = new MockNative();
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  await assert.rejects(
    bridge.request("not-a-port", "op", {}),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_CAPABILITY_DISABLED",
  );
});

test("request timeout rejects and cancels remote work", async () => {
  const mock = new MockNative();
  mock.on("dns", "lookup", () => new Promise<JsonValue>(() => undefined));
  const bridge = new SureAndroidBridge(mock, { requestTimeoutMs: 20 });
  await bridge.connect();
  const request = bridge.request("dns", "lookup", { name: "example.com" });
  await tick();
  const target = mock.requests[mock.requests.length - 1];
  assert.ok(target !== undefined);
  await assert.rejects(
    request,
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_TIMEOUT",
  );
  assert.ok(mock.cancelledTargets.includes(target.id));
});

test("closing the bridge rejects pending work", async () => {
  const mock = new MockNative();
  mock.on("dns", "lookup", () => new Promise<JsonValue>(() => undefined));
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  const request = bridge.request("dns", "lookup", { name: "example.com" });
  bridge.close();
  await assert.rejects(
    request,
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_BRIDGE_CLOSED",
  );
  assert.equal(bridge.isClosed, true);
});

test("malformed native messages emit a protocol error", async () => {
  const mock = new MockNative();
  const bridge = new SureAndroidBridge(mock);
  await bridge.connect();
  const errors: BridgeError[] = [];
  bridge.on("error", (error) => errors.push(error));
  mock.sendRaw("{");
  assert.equal(errors[0]?.code, "E_ANDROID_BRIDGE_PROTOCOL");
  mock.sendRaw(JSON.stringify({ id: 999, ok: false, code: "E_ANDROID_INTERNAL", message: "late" }));
  assert.equal(errors.length, 1);
});
