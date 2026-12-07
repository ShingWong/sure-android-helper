// SPDX-License-Identifier: MIT

import { encodeBase64, decodeBase64 } from "./base64.js";
import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";
import type { JsonValue } from "./types.js";

export interface HttpRequestInit {
  readonly url: string;
  readonly method?: string;
  readonly headers?: Readonly<Record<string, string>>;
  readonly body?: ArrayBuffer | Uint8Array | string;
  readonly timeoutMs?: number;
  readonly maxBytes?: number;
  readonly redirect?: "follow" | "manual" | "error";
}

export interface HttpResponse {
  readonly status: number;
  readonly headers: Readonly<Record<string, string>>;
  readonly body: Uint8Array;
}

function bodyToBytes(body: ArrayBuffer | Uint8Array | string): Uint8Array {
  if (typeof body === "string") return new TextEncoder().encode(body);
  if (body instanceof Uint8Array) return new Uint8Array(body);
  return new Uint8Array(body.slice(0));
}

function headerRecord(value: JsonValue | undefined): Record<string, string> {
  if (value === undefined || typeof value !== "object" || value === null || Array.isArray(value)) return {};
  const out: Record<string, string> = {};
  for (const [key, item] of Object.entries(value)) {
    if (typeof item === "string") out[key.toLowerCase()] = item;
  }
  return out;
}

export class HttpClient {
  constructor(private readonly bridge: SureAndroidBridge) {}

  async fetch(request: HttpRequestInit): Promise<HttpResponse> {
    let parsed: URL;
    try {
      parsed = new URL(request.url);
    } catch (error) {
      throw new BridgeError("E_ANDROID_HTTP_FAILED", "url is invalid", null, error);
    }
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
      throw new BridgeError("E_ANDROID_HTTP_FAILED", "only http(s) URLs are supported");
    }
    const body = request.body === undefined ? null : bodyToBytes(request.body);
    const params: { [key: string]: JsonValue } = {
      url: parsed.toString(),
      method: request.method ?? "GET",
      headers: headerRecord(request.headers as JsonValue | undefined),
      redirect: request.redirect ?? "follow",
    };
    if (body !== null) params["bodyBase64"] = encodeBase64(body);
    if (request.timeoutMs !== undefined) params["timeoutMs"] = request.timeoutMs;
    if (request.maxBytes !== undefined) params["maxBytes"] = request.maxBytes;
    const result = await this.bridge.request("http", "fetch", params);
    if (typeof result !== "object" || result === null || Array.isArray(result)) {
      throw new BridgeError("E_ANDROID_HTTP_FAILED", "http result must be an object");
    }
    const record = result as { [key: string]: JsonValue };
    const status = record["status"];
    if (typeof status !== "number" || !Number.isSafeInteger(status)) {
      throw new BridgeError("E_ANDROID_HTTP_FAILED", "http result is missing status");
    }
    const bodyBase64 = record["bodyBase64"];
    let responseBody: Uint8Array;
    try {
      responseBody = typeof bodyBase64 === "string" ? decodeBase64(bodyBase64) : new Uint8Array(0);
    } catch (error) {
      throw new BridgeError("E_ANDROID_HTTP_FAILED", "http body is not base64", null, error);
    }
    return {
      status,
      headers: headerRecord(record["headers"]),
      body: responseBody,
    };
  }
}
