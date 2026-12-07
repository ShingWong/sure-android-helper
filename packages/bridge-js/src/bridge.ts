// SPDX-License-Identifier: MIT

import { decodeBase64, encodeBase64 } from "./base64.js";
import { BridgeError, asBridgeError } from "./errors.js";
import type {
  BridgeEventMap,
  BridgeOptions,
  CloseEvent,
  CreditEvent,
  HelloResult,
  JsonValue,
  RequestOptions,
  StreamEvent,
  WebMessagePort,
} from "./types.js";
import { decodeBinaryFrame, encodeBinaryFrame, toUint8Array, utf8Encode } from "./wire.js";

const DEFAULT_MAX_FRAME_BYTES = 64 * 1024;
const DEFAULT_MAX_CHUNK_BYTES = 64 * 1024;
const DEFAULT_CREDIT_WINDOW_BYTES = 256 * 1024;
const DEFAULT_HANDSHAKE_TIMEOUT_MS = 5_000;
const DEFAULT_REQUEST_TIMEOUT_MS = 30_000;
const MAX_HANDLE_LENGTH = 128;

interface PendingRequest {
  readonly id: number;
  readonly port: string;
  readonly op: string;
  readonly resolve: (value: JsonValue) => void;
  readonly reject: (error: BridgeError) => void;
  timer: ReturnType<typeof setTimeout> | null;
  signal: AbortSignal | null;
  abortListener: (() => void) | null;
}

interface Waiter {
  readonly bytes: number;
  readonly resolve: () => void;
  readonly reject: (error: BridgeError) => void;
  readonly signal: AbortSignal | null;
  readonly abortListener: (() => void) | null;
}

/** Per-handle write credit. The native side replenishes with `credit` deltas. */
class CreditLedger {
  private available: number;
  private readonly waiters: Waiter[] = [];

  constructor(
    readonly handle: string,
    readonly windowBytes: number,
  ) {
    this.available = windowBytes;
  }

  get remaining(): number {
    return this.available;
  }

  acquire(bytes: number, signal?: AbortSignal): Promise<void> {
    if (bytes <= 0) return Promise.resolve();
    if (bytes > this.windowBytes) {
      return Promise.reject(
        new BridgeError("E_ANDROID_FRAME_TOO_LARGE", `chunk ${bytes} exceeds credit window ${this.windowBytes}`),
      );
    }
    if (signal?.aborted) {
      return Promise.reject(new BridgeError("E_ANDROID_BRIDGE_CANCELLED", "write aborted"));
    }
    if (this.available >= bytes) {
      this.available -= bytes;
      return Promise.resolve();
    }
    return new Promise<void>((resolve, reject) => {
      const waiter: Waiter = {
        bytes,
        resolve: () => {
          this.available -= bytes;
          resolve();
        },
        reject,
        signal: signal ?? null,
        abortListener: null,
      };
      const pending = waiter as Waiter & { abortListener: (() => void) | null };
      if (signal !== undefined) {
        pending.abortListener = () => {
          const index = this.waiters.indexOf(pending);
          if (index >= 0) this.waiters.splice(index, 1);
          reject(new BridgeError("E_ANDROID_BRIDGE_CANCELLED", "write aborted while waiting for credit"));
        };
        signal.addEventListener("abort", pending.abortListener, { once: true });
      }
      this.waiters.push(pending);
    });
  }

  release(bytes: number): void {
    if (bytes <= 0) return;
    this.available = Math.min(this.windowBytes, this.available + bytes);
    this.drain();
  }

  private drain(): void {
    while (this.waiters.length > 0) {
      const head = this.waiters[0];
      if (head === undefined || head.bytes > this.available) break;
      this.waiters.shift();
      if (head.abortListener !== null) head.signal?.removeEventListener("abort", head.abortListener);
      head.resolve();
    }
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function positiveInteger(value: unknown): number | null {
  return typeof value === "number" && Number.isSafeInteger(value) && value > 0 ? value : null;
}

function asJsonValue(value: unknown): JsonValue {
  if (value === null || typeof value === "string" || typeof value === "number" || typeof value === "boolean") {
    return value;
  }
  if (Array.isArray(value)) return value.map((item) => asJsonValue(item));
  if (isRecord(value)) {
    const out: { [key: string]: JsonValue } = {};
    for (const [key, item] of Object.entries(value)) out[key] = asJsonValue(item);
    return out;
  }
  return null;
}

/**
 * Client half of the sure-android-helper WebView bridge.
 *
 * One instance owns one `WebMessagePort`, negotiates the protocol at
 * `bridge:hello`, and multiplexes every `{id, port, op, params}` request.
 * Stream data uses binary frames when negotiated and base64 fallback otherwise;
 * callers always see `Uint8Array`.
 */
export class SureAndroidBridge {
  private readonly port: WebMessagePort;
  private readonly options: Required<Omit<BridgeOptions, "binary">> & { binary: "auto" | "never" };
  private readonly pending = new Map<number, PendingRequest>();
  private readonly listeners = new Map<
    keyof BridgeEventMap,
    Set<(value: BridgeEventMap[keyof BridgeEventMap]) => void>
  >();
  private readonly ledgers = new Map<string, CreditLedger>();
  private readonly streamSequences = new Map<string, number>();
  private nextId = 0;
  private closed = false;
  private helloValue: HelloResult | null = null;
  private handshake: Promise<HelloResult> | null = null;
  private negotiatedMaxFrame = DEFAULT_MAX_FRAME_BYTES;
  private negotiatedMaxChunk = DEFAULT_MAX_CHUNK_BYTES;
  private negotiatedWindow = DEFAULT_CREDIT_WINDOW_BYTES;
  private binary = false;

  constructor(port: WebMessagePort, options: BridgeOptions = {}) {
    this.port = port;
    const requestedMax = positiveInteger(options.maxFrameBytes) ?? DEFAULT_MAX_FRAME_BYTES;
    this.options = {
      binary: options.binary ?? "auto",
      maxFrameBytes: requestedMax,
      handshakeTimeoutMs: positiveInteger(options.handshakeTimeoutMs) ?? DEFAULT_HANDSHAKE_TIMEOUT_MS,
      requestTimeoutMs: positiveInteger(options.requestTimeoutMs) ?? DEFAULT_REQUEST_TIMEOUT_MS,
      clientVersion: options.clientVersion ?? "0.0.0-m1a",
    };
    this.negotiatedMaxFrame = requestedMax;
    this.port.onmessage = (event) => this.handleMessage(event.data);
  }

  get connected(): boolean {
    return this.helloValue !== null && !this.closed;
  }

  get isClosed(): boolean {
    return this.closed;
  }

  get hello(): HelloResult | null {
    return this.helloValue;
  }

  get maxFrameBytes(): number {
    return this.negotiatedMaxFrame;
  }

  get maxChunkBytes(): number {
    return this.negotiatedMaxChunk;
  }

  get creditWindowBytes(): number {
    return this.negotiatedWindow;
  }

  get binaryMode(): boolean {
    return this.binary;
  }

  /** Perform (or reuse) the `bridge:hello` handshake. */
  connect(): Promise<HelloResult> {
    if (this.helloValue !== null) return Promise.resolve(this.helloValue);
    if (this.handshake !== null) return this.handshake;
    if (this.closed) {
      return Promise.reject(new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed"));
    }
    this.handshake = this.performHandshake();
    return this.handshake;
  }

  private async performHandshake(): Promise<HelloResult> {
    const requestedBinary = this.options.binary !== "never";
    const result = await this.sendRequest(
      "bridge",
      "hello",
      {
        protocol: 1,
        clientVersion: this.options.clientVersion,
        binarySupported: requestedBinary,
        maxFrameBytes: this.options.maxFrameBytes,
      },
      { timeoutMs: this.options.handshakeTimeoutMs },
      true,
    );
    if (!isRecord(result)) {
      throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "handshake result must be an object");
    }
    const protocol = result["protocol"];
    if (protocol !== 1) {
      throw new BridgeError(
        "E_ANDROID_BRIDGE_PROTOCOL",
        `unsupported bridge protocol ${String(protocol)}`,
      );
    }
    const nativeMaxFrame = positiveInteger(result["maxFrameBytes"]) ?? this.options.maxFrameBytes;
    const nativeMaxChunk = positiveInteger(result["maxChunkBytes"]) ?? DEFAULT_MAX_CHUNK_BYTES;
    const nativeWindow = positiveInteger(result["creditWindowBytes"]) ?? DEFAULT_CREDIT_WINDOW_BYTES;
    this.negotiatedMaxFrame = Math.min(this.options.maxFrameBytes, nativeMaxFrame);
    this.negotiatedWindow = nativeWindow;
    this.negotiatedMaxChunk = Math.max(1, Math.min(nativeMaxChunk, this.negotiatedMaxFrame, nativeWindow));
    this.binary = requestedBinary && result["binarySupported"] === true;
    const capabilities = Array.isArray(result["capabilities"])
      ? result["capabilities"].filter((item): item is string => typeof item === "string")
      : [];
    this.helloValue = {
      protocol: 1,
      bridgeVersion: typeof result["bridgeVersion"] === "string" ? result["bridgeVersion"] : "unknown",
      webviewVersion: typeof result["webviewVersion"] === "string" ? result["webviewVersion"] : "unknown",
      capabilities,
      binarySupported: this.binary,
      maxFrameBytes: this.negotiatedMaxFrame,
      maxChunkBytes: this.negotiatedMaxChunk,
      creditWindowBytes: this.negotiatedWindow,
    };
    return this.helloValue;
  }

  /** Send one RPC request and await its response envelope. */
  async request(
    port: string,
    op: string,
    params: JsonValue = {},
    options: RequestOptions = {},
  ): Promise<JsonValue> {
    await this.connect();
    if (this.closed) throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    return this.sendRequest(port, op, params, options, false);
  }

  /** Explicitly cancel an in-flight request by id. */
  async cancel(targetId: number): Promise<void> {
    if (this.closed) throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    await this.sendRequest(
      "bridge",
      "cancel",
      { target: targetId },
      { timeoutMs: Math.min(this.options.requestTimeoutMs, 5_000) },
      false,
    );
  }

  /** Open a credit ledger for a native stream handle. */
  openStream(handle: string, creditWindowBytes?: number): void {
    if (handle.length === 0 || handle.length > MAX_HANDLE_LENGTH) {
      throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "stream handle is invalid");
    }
    if (this.ledgers.has(handle)) return;
    const windowBytes = positiveInteger(creditWindowBytes) ?? this.negotiatedWindow;
    this.ledgers.set(handle, new CreditLedger(handle, windowBytes));
    this.streamSequences.set(handle, 0);
  }

  /** Close one stream ledger after the native side closes the handle. */
  closeStream(handle: string): void {
    this.ledgers.delete(handle);
    this.streamSequences.delete(handle);
  }

  /**
   * Write bytes to a native stream handle under the credit window. Chunks are
   * sent in negotiated order and each native acknowledgement returns credit.
   */
  async writeStream(
    port: string,
    handle: string,
    data: ArrayBuffer | Uint8Array,
    options: RequestOptions = {},
  ): Promise<number> {
    await this.connect();
    if (this.closed) throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    const bytes = toUint8Array(data);
    if (bytes.length === 0) return 0;
    let ledger = this.ledgers.get(handle);
    if (ledger === undefined) {
      this.openStream(handle);
      ledger = this.ledgers.get(handle);
    }
    if (ledger === undefined) throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "stream ledger unavailable");
    let sequence = this.streamSequences.get(handle) ?? 0;
    let offset = 0;
    const inFlight: Promise<void>[] = [];
    let failure: BridgeError | null = null;
    try {
      while (offset < bytes.length) {
        if (failure !== null) break;
        if (options.signal?.aborted) {
          throw new BridgeError("E_ANDROID_BRIDGE_CANCELLED", "stream write aborted");
        }
        const size = Math.min(this.negotiatedMaxChunk, ledger.windowBytes, bytes.length - offset);
        await ledger.acquire(size, options.signal);
        if (failure !== null) {
          ledger.release(size);
          break;
        }
        const chunk = bytes.subarray(offset, offset + size);
        const chunkSequence = sequence;
        const chunkPromise = this.sendChunk(port, handle, chunkSequence, chunk, options).then(
          (result) => {
            const credited = isRecord(result) ? positiveInteger(result["credit"]) : null;
            ledger.release(credited ?? size);
          },
          (error: unknown) => {
            ledger.release(size);
            if (failure === null) failure = asBridgeError(error);
          },
        );
        inFlight.push(chunkPromise);
        offset += size;
        sequence += 1;
        this.streamSequences.set(handle, sequence);
      }
    } catch (error) {
      if (failure === null) failure = asBridgeError(error);
    }
    if (failure !== null && (failure as BridgeError).code === "E_ANDROID_BRIDGE_CANCELLED") {
      void Promise.allSettled(inFlight);
      throw failure;
    }
    await Promise.all(inFlight);
    if (failure !== null) throw failure;
    return bytes.length;
  }

  /** Subscribe to a bridge event. Returns an unsubscribe function. */
  on<K extends keyof BridgeEventMap>(event: K, handler: (value: BridgeEventMap[K]) => void): () => void {
    let set = this.listeners.get(event);
    if (set === undefined) {
      set = new Set();
      this.listeners.set(event, set);
    }
    const wrapped = handler as (value: BridgeEventMap[keyof BridgeEventMap]) => void;
    set.add(wrapped);
    return () => {
      this.listeners.get(event)?.delete(wrapped);
    };
  }

  /** Subscribe to `data` events for one handle. */
  onStreamData(port: string, handle: string, handler: (event: StreamEvent) => void): () => void {
    // Handles are unique per bridge, so the port is advisory for consumers.
    void port;
    return this.on("data", (event) => {
      if (event.handle === handle) handler(event);
    });
  }

  /** Subscribe to `close` events for one handle. */
  onStreamClose(handle: string, handler: (event: CloseEvent) => void): () => void {
    return this.on("close", (event) => {
      if (event.handle === handle) handler(event);
    });
  }

  /** Reject all pending work and detach from the port. */
  close(): void {
    if (this.closed) return;
    this.closed = true;
    const error = new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    for (const pending of [...this.pending.values()]) this.settle(pending, error);
    this.pending.clear();
    this.ledgers.clear();
    this.streamSequences.clear();
    this.port.onmessage = null;
    try {
      this.port.close?.();
    } catch {
      // Closing an already-dead WebView port is not actionable.
    }
  }

  private sendChunk(
    port: string,
    handle: string,
    sequence: number,
    chunk: Uint8Array,
    options: RequestOptions,
  ): Promise<JsonValue> {
    if (this.binary) {
      const { id, promise } = this.createPending(port, "chunk", options);
      if (!this.pending.has(id)) return promise;
      try {
        const frame = encodeBinaryFrame({ id, port, handle, seq: sequence, payload: chunk });
        this.port.postMessage(frame.buffer);
      } catch (error) {
        this.rejectPending(id, asBridgeError(error));
      }
      return promise;
    }
    return this.sendRequest(
      port,
      "chunk",
      { handle, seq: sequence, dataBase64: encodeBase64(chunk) },
      options,
      false,
    );
  }

  private async sendRequest(
    port: string,
    op: string,
    params: JsonValue,
    options: RequestOptions,
    skipReady: boolean,
  ): Promise<JsonValue> {
    if (this.closed) throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    if (!skipReady && this.helloValue === null) await this.connect();
    if (this.closed) throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    const { id, promise } = this.createPending(port, op, options);
    if (!this.pending.has(id)) return promise;
    const text = JSON.stringify({ id, port, op, params });
    try {
      this.postControl(text);
    } catch (error) {
      this.rejectPending(id, asBridgeError(error));
    }
    return promise;
  }

  private createPending(
    port: string,
    op: string,
    options: RequestOptions,
  ): { id: number; promise: Promise<JsonValue> } {
    this.nextId += 1;
    const id = this.nextId;
    let resolveRequest: (value: JsonValue) => void = () => undefined;
    let rejectRequest: (error: BridgeError) => void = () => undefined;
    const promise = new Promise<JsonValue>((resolve, reject) => {
      resolveRequest = resolve;
      rejectRequest = reject;
    });
    const pending: PendingRequest = {
      id,
      port,
      op,
      resolve: resolveRequest,
      reject: rejectRequest,
      timer: null,
      signal: options.signal ?? null,
      abortListener: null,
    };
    this.pending.set(id, pending);
    const timeoutMs = positiveInteger(options.timeoutMs) ?? this.options.requestTimeoutMs;
    pending.timer = setTimeout(() => {
      if (!this.pending.has(id)) return;
      this.rejectPending(id, new BridgeError("E_ANDROID_BRIDGE_TIMEOUT", `request ${op} timed out`, id));
      this.cancelRemote(id);
    }, timeoutMs);
    if (options.signal !== undefined) {
      if (options.signal.aborted) {
        this.rejectPending(id, new BridgeError("E_ANDROID_BRIDGE_CANCELLED", "request aborted", id));
      } else {
        pending.abortListener = () => {
          if (!this.pending.has(id)) return;
          this.rejectPending(id, new BridgeError("E_ANDROID_BRIDGE_CANCELLED", "request aborted", id));
          this.cancelRemote(id);
        };
        options.signal.addEventListener("abort", pending.abortListener, { once: true });
      }
    }
    return { id, promise };
  }

  private cancelRemote(targetId: number): void {
    if (this.closed) return;
    const { id, promise } = this.createPending("bridge", "cancel", {
      timeoutMs: Math.min(this.options.requestTimeoutMs, 5_000),
    });
    const text = JSON.stringify({ id, port: "bridge", op: "cancel", params: { target: targetId } });
    try {
      this.postControl(text);
    } catch {
      this.rejectPending(id, new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed", id));
    }
    void promise.catch(() => undefined);
  }

  private postControl(text: string): void {
    if (this.closed) throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "bridge is closed");
    const bytes = utf8Encode(text).length;
    const maxControlBytes = this.negotiatedMaxFrame * 2;
    if (bytes > maxControlBytes) {
      throw new BridgeError("E_ANDROID_FRAME_TOO_LARGE", `control frame ${bytes} exceeds ${maxControlBytes}`);
    }
    try {
      this.port.postMessage(text);
    } catch (error) {
      throw new BridgeError("E_ANDROID_BRIDGE_CLOSED", "port rejected the message", null, error);
    }
  }

  private rejectPending(id: number, error: BridgeError): void {
    const pending = this.pending.get(id);
    if (pending === undefined) return;
    this.settle(pending, error);
    this.pending.delete(id);
  }

  private settle(pending: PendingRequest, error: BridgeError | null, value?: JsonValue): void {
    if (pending.timer !== null) {
      clearTimeout(pending.timer);
      pending.timer = null;
    }
    if (pending.abortListener !== null && pending.signal !== null) {
      pending.signal.removeEventListener("abort", pending.abortListener);
      pending.abortListener = null;
    }
    if (error === null) pending.resolve(value ?? null);
    else pending.reject(error);
  }

  private handleMessage(data: unknown): void {
    try {
      if (typeof data === "string") {
        this.handleText(data);
        return;
      }
      if (data instanceof ArrayBuffer || data instanceof Uint8Array) {
        this.handleBinary(toUint8Array(data));
        return;
      }
      this.emit("error", new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "unsupported message data type"));
    } catch (error) {
      this.emit("error", asBridgeError(error));
    }
  }

  private handleText(text: string): void {
    let parsed: unknown;
    try {
      parsed = JSON.parse(text);
    } catch (error) {
      this.emit("error", new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "message is not JSON", null, error));
      return;
    }
    if (!isRecord(parsed)) {
      this.emit("error", new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "message must be a JSON object"));
      return;
    }
    const id = parsed["id"];
    if (typeof id === "number") {
      const pending = this.pending.get(id);
      if (pending === undefined) return;
      if (parsed["ok"] === true) {
        this.settle(pending, null, asJsonValue(parsed["result"]));
      } else if (parsed["ok"] === false) {
        const code = typeof parsed["code"] === "string" ? parsed["code"] : "E_ANDROID_INTERNAL";
        const message = typeof parsed["message"] === "string" ? parsed["message"] : "bridge request failed";
        this.settle(pending, new BridgeError(code, message, id));
      } else {
        this.settle(pending, new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "response is missing ok", id));
      }
      this.pending.delete(id);
      return;
    }
    const event = parsed["event"];
    if (typeof event === "string") {
      this.handleEvent(event, parsed);
    }
  }

  private handleBinary(bytes: Uint8Array): void {
    let frame;
    try {
      frame = decodeBinaryFrame(bytes, this.negotiatedMaxFrame);
    } catch (error) {
      this.emit("error", asBridgeError(error));
      return;
    }
    this.emit("data", { handle: frame.handle, seq: frame.seq, data: frame.payload });
  }

  private handleEvent(event: string, envelope: Record<string, unknown>): void {
    const port = typeof envelope["port"] === "string" ? envelope["port"] : null;
    const params = isRecord(envelope["params"]) ? envelope["params"] : {};
    if (event === "data") {
      this.handleDataEvent(port, params);
      return;
    }
    if (event === "credit") {
      const handle = params["handle"];
      const bytes = params["bytes"];
      if (typeof handle === "string" && typeof bytes === "number" && Number.isSafeInteger(bytes) && bytes >= 0) {
        const value: CreditEvent = { handle, bytes };
        this.emit("credit", value);
      } else {
        this.emit("error", new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "credit event is malformed"));
      }
      return;
    }
    if (event === "close") {
      const handle = params["handle"];
      if (typeof handle === "string") {
        const value: CloseEvent = {
          handle,
          ...(typeof params["code"] === "string" ? { code: params["code"] } : {}),
          ...(typeof params["message"] === "string" ? { message: params["message"] } : {}),
        };
        this.closeStream(handle);
        this.emit("close", value);
      }
      return;
    }
    if (event === "error") {
      const code = typeof params["code"] === "string" ? params["code"] : "E_ANDROID_INTERNAL";
      const message = typeof params["message"] === "string" ? params["message"] : "native bridge error";
      this.emit("error", new BridgeError(code, message));
    }
  }

  private handleDataEvent(port: string | null, params: Record<string, unknown>): void {
    const handle = params["handle"];
    const seq = params["seq"];
    const dataBase64 = params["dataBase64"];
    if (
      typeof handle !== "string" ||
      typeof seq !== "number" ||
      !Number.isSafeInteger(seq) ||
      seq < 0 ||
      typeof dataBase64 !== "string"
    ) {
      this.emit("error", new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "data event is malformed"));
      return;
    }
    let bytes: Uint8Array;
    try {
      bytes = decodeBase64(dataBase64);
    } catch (error) {
      this.emit("error", new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "data event is not base64", null, error));
      return;
    }
    if (bytes.length > this.negotiatedMaxFrame) {
      this.emit(
        "error",
        new BridgeError("E_ANDROID_FRAME_TOO_LARGE", `data event ${bytes.length} exceeds ${this.negotiatedMaxFrame}`),
      );
      return;
    }
    const value: StreamEvent = { handle, seq, data: bytes };
    // The port is retained by the bridge, not the event; callers filter by handle.
    void port;
    this.emit("data", value);
  }

  private emit<K extends keyof BridgeEventMap>(event: K, value: BridgeEventMap[K]): void {
    const handlers = this.listeners.get(event);
    if (handlers === undefined) return;
    for (const handler of [...handlers]) {
      try {
        handler(value as BridgeEventMap[keyof BridgeEventMap]);
      } catch (error) {
        console.error("sure-android-bridge listener failed", error);
      }
    }
  }
}
