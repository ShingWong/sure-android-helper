// SPDX-License-Identifier: MIT

/** JSON-safe value accepted by the bridge wire protocol. */
export type JsonPrimitive = string | number | boolean | null;
export type JsonValue = JsonPrimitive | JsonValue[] | { [key: string]: JsonValue };

/** Message shapes a WebView `WebMessageListener` object can carry. */
export type WebMessageData = string | ArrayBuffer | Uint8Array;

export interface WebMessageEventLike {
  readonly data: unknown;
}

/**
 * The tiny surface shared by `WebViewCompat.addWebMessageListener` (exposed as
 * `window.<name>`) and the deterministic mock port used by `node --test`.
 */
export interface WebMessagePort {
  postMessage(message: string | ArrayBuffer | Uint8Array): void;
  onmessage: ((event: WebMessageEventLike) => void) | null;
  close?: () => void;
}

export interface HelloResult {
  readonly protocol: number;
  readonly bridgeVersion: string;
  readonly webviewVersion: string;
  readonly capabilities: readonly string[];
  readonly binarySupported: boolean;
  readonly maxFrameBytes: number;
  readonly maxChunkBytes: number;
  readonly creditWindowBytes: number;
}

export interface BridgeOptions {
  /** `auto` uses binary when both sides support it; `never` forces base64. */
  readonly binary?: "auto" | "never";
  /** Requested payload/frame cap; native may lower it. Default 64 KiB. */
  readonly maxFrameBytes?: number;
  /** Handshake timeout. Default 5 seconds. */
  readonly handshakeTimeoutMs?: number;
  /** Default per-request timeout. Default 30 seconds. */
  readonly requestTimeoutMs?: number;
  /** Client version reported in `bridge:hello`. */
  readonly clientVersion?: string;
}

export interface RequestOptions {
  readonly timeoutMs?: number;
  readonly signal?: AbortSignal;
}

export interface StreamEvent {
  readonly handle: string;
  readonly seq: number;
  readonly data: Uint8Array;
}

export interface CloseEvent {
  readonly handle: string;
  readonly code?: string;
  readonly message?: string;
}

export interface CreditEvent {
  readonly handle: string;
  readonly bytes: number;
}

export interface BridgeEventMap {
  readonly error: import("./errors.js").BridgeError;
  readonly data: StreamEvent;
  readonly credit: CreditEvent;
  readonly close: CloseEvent;
}
