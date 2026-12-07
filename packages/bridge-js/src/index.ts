// SPDX-License-Identifier: MIT

export { SureAndroidBridge } from "./bridge.js";
export { SureAndroidClient } from "./client.js";
export { DnsClient } from "./dns.js";
export type { DnsLookupOptions, DnsRecord, DnsRecordType } from "./dns.js";
export { BridgeError, asBridgeError, isBridgeError } from "./errors.js";
export { HttpClient } from "./http.js";
export type { HttpRequestInit, HttpResponse } from "./http.js";
export { KeystoreClient } from "./keystore.js";
export { LifecycleClient } from "./lifecycle.js";
export type { ForegroundStartOptions } from "./lifecycle.js";
export { PluginClient } from "./plugins.js";
export { SqliteClient } from "./sqlite.js";
export type { SqliteExecResult, SqliteStatement, SqliteValue } from "./sqlite.js";
export { TcpClient, TcpHandle } from "./tcp.js";
export type { TcpOpenOptions, TcpStartTlsOptions } from "./tcp.js";
export type {
  BridgeEventMap,
  BridgeOptions,
  CloseEvent,
  CreditEvent,
  HelloResult,
  JsonPrimitive,
  JsonValue,
  RequestOptions,
  StreamEvent,
  WebMessageData,
  WebMessageEventLike,
  WebMessagePort,
} from "./types.js";
export { decodeBase64, encodeBase64 } from "./base64.js";
