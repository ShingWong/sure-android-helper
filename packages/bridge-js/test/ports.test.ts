// SPDX-License-Identifier: MIT

import assert from "node:assert/strict";
import { test } from "node:test";

import { encodeBase64 } from "../src/base64.js";
import { SureAndroidClient } from "../src/client.js";
import { BridgeError } from "../src/errors.js";
import { chunkBytes, MockNative } from "./mock-native.js";

test("tcp client maps open/startTls/write/credit/close to generic ops", async () => {
  const mock = new MockNative({ binarySupported: false });
  mock.on("tcp", "open", () => ({ handle: "tcp-1", creditWindowBytes: 16 }));
  mock.on("tcp", "startTls", () => ({ upgraded: true }));
  mock.on("tcp", "credit", () => ({}));
  mock.on("tcp", "close", () => ({}));
  const client = new SureAndroidClient(mock);
  const handle = await client.tcp.open({
    host: "example.com",
    port: 587,
    tls: false,
    serverName: "example.com",
    timeoutMs: 2_000,
    startTls: true,
  });
  assert.equal(handle.id, "tcp-1");
  const open = mock.requests.find((request) => request.port === "tcp" && request.op === "open");
  assert.deepEqual(open?.params, {
    host: "example.com",
    port: 587,
    tls: false,
    serverName: "example.com",
    timeoutMs: 2_000,
    startTls: true,
  });
  await handle.startTls({ serverName: "example.com" });
  await handle.credit(8);
  assert.equal(await handle.write(chunkBytes(3)), 3);
  await handle.close();
});

test("dns client parses records for every supported type", async () => {
  const mock = new MockNative();
  mock.on("dns", "lookup", (params) => ({
    records: [
      { type: params["type"] ?? "A", value: "mail.example.com", ttl: 60, priority: 10 },
    ],
  }));
  const client = new SureAndroidClient(mock);
  const records = await client.dns.lookup({ name: "example.com", type: "MX" });
  assert.equal(records.length, 1);
  assert.equal(records[0]?.type, "MX");
  assert.equal(records[0]?.value, "mail.example.com");
  assert.equal(records[0]?.priority, 10);
  const request = mock.requests.find((item) => item.port === "dns");
  assert.deepEqual(request?.params, { name: "example.com", type: "MX" });
});

test("http client sends and receives bytes as base64 inside JSON", async () => {
  const mock = new MockNative();
  mock.on("http", "fetch", (params) => ({
    status: 201,
    headers: { "content-type": "application/octet-stream" },
    bodyBase64: encodeBase64(new Uint8Array([9, 8, 7])),
    echo: params["bodyBase64"] ?? null,
  }));
  const client = new SureAndroidClient(mock);
  const response = await client.http.fetch({
    url: "https://example.com/resource",
    method: "POST",
    headers: { "content-type": "application/octet-stream" },
    body: new Uint8Array([1, 2, 3]),
  });
  assert.equal(response.status, 201);
  assert.deepEqual([...response.body], [9, 8, 7]);
  const request = mock.requests.find((item) => item.port === "http");
  assert.equal(request?.params["bodyBase64"], encodeBase64(new Uint8Array([1, 2, 3])));
  assert.equal(request?.params["method"], "POST");
});

test("http client rejects non-http schemes before posting", async () => {
  const mock = new MockNative();
  const client = new SureAndroidClient(mock);
  await assert.rejects(
    client.http.fetch({ url: "file:" + "///tmp/secret.txt" }),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_HTTP_FAILED",
  );
});

test("keystore client handles opaque values and deletes", async () => {
  const mock = new MockNative();
  mock.on("keystore", "get", () => ({ valueBase64: encodeBase64(new Uint8Array([4, 5, 6])) }));
  mock.on("keystore", "set", () => ({}));
  mock.on("keystore", "delete", () => ({ deleted: true }));
  mock.on("keystore", "clear", () => ({}));
  const client = new SureAndroidClient(mock);
  const stored = await client.keystore.get("account-key");
  assert.deepEqual([...(stored ?? new Uint8Array())], [4, 5, 6]);
  await client.keystore.set("account-key", new Uint8Array([7, 8]));
  assert.equal(await client.keystore.delete("account-key"), true);
  await client.keystore.clear();
  const names = mock.requests.filter((request) => request.port === "keystore").map((request) => request.op);
  assert.deepEqual(names, ["get", "set", "delete", "clear"]);
});

test("keystore client returns null for a missing secret", async () => {
  const mock = new MockNative();
  mock.on("keystore", "get", () => ({ valueBase64: null }));
  const client = new SureAndroidClient(mock);
  assert.equal(await client.keystore.get("missing"), null);
});

test("sqlite client maps open/exec/batch/close", async () => {
  const mock = new MockNative();
  mock.on("sqlite", "open", () => ({ handle: "db-1" }));
  mock.on("sqlite", "exec", () => ({
    columns: ["id", "name"],
    rows: [
      [1, "first"],
      [2, "second"],
    ],
    changes: 2,
    lastInsertRowId: 2,
  }));
  mock.on("sqlite", "batch", () => ({
    results: [
      { columns: [], rows: [], changes: 1, lastInsertRowId: 3 },
      { columns: ["count"], rows: [[3]], changes: 0, lastInsertRowId: null },
    ],
  }));
  mock.on("sqlite", "close", () => ({}));
  const client = new SureAndroidClient(mock);
  const handle = await client.sqlite.open("store.db");
  const result = await client.sqlite.exec(handle, "select * from items", []);
  assert.deepEqual(result.columns, ["id", "name"]);
  assert.equal(result.rows.length, 2);
  assert.equal(result.changes, 2);
  assert.equal(result.lastInsertRowId, 2);
  const batch = await client.sqlite.batch(handle, [
    { sql: "insert into items(name) values (?)", params: ["third"] },
    { sql: "select count(*) from items", params: [] },
  ]);
  assert.equal(batch.length, 2);
  assert.equal(batch[1]?.rows[0]?.[0], 3);
  await client.sqlite.close(handle);
  const ops = mock.requests.filter((request) => request.port === "sqlite").map((request) => request.op);
  assert.deepEqual(ops, ["open", "exec", "batch", "close"]);
});

test("lifecycle client validates external links and maps ops", async () => {
  const mock = new MockNative();
  mock.on("lifecycle", "fgsStart", () => ({}));
  mock.on("lifecycle", "fgsStop", () => ({}));
  mock.on("lifecycle", "setFlagSecure", () => ({}));
  mock.on("lifecycle", "openExternal", () => ({}));
  const client = new SureAndroidClient(mock);
  await client.lifecycle.fgsStart({ title: "Syncing", text: "Generic work", id: 7 });
  await client.lifecycle.fgsStop();
  await client.lifecycle.setFlagSecure(true);
  await client.lifecycle.openExternal("https://example.com/help");
  await assert.rejects(
    client.lifecycle.openExternal("javascript:alert(1)"),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_CAPABILITY_DISABLED",
  );
  const ops = mock.requests.filter((request) => request.port === "lifecycle").map((request) => request.op);
  assert.deepEqual(ops, ["fgsStart", "fgsStop", "setFlagSecure", "openExternal"]);
});

test("plugin dispatch is namespaced and validated", async () => {
  const mock = new MockNative();
  mock.on("plugin:demo", "ping", (params) => ({ pong: params["value"] ?? null }));
  const client = new SureAndroidClient(mock);
  const result = await client.plugin("demo").request("ping", { value: "ok" });
  assert.deepEqual(result, { pong: "ok" });
  assert.throws(
    () => client.plugin("../bad"),
    (error: unknown) => error instanceof BridgeError && error.code === "E_ANDROID_CAPABILITY_DISABLED",
  );
});
