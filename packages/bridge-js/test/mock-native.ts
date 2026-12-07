// SPDX-License-Identifier: MIT

import { decodeBase64, encodeBase64 } from "../src/base64.js";
import type { JsonValue, WebMessageEventLike, WebMessagePort } from "../src/types.js";
import { decodeBinaryFrame, encodeBinaryFrame, toUint8Array } from "../src/wire.js";

export interface MockOptions {
  readonly protocol?: number;
  readonly binarySupported?: boolean;
  readonly maxFrameBytes?: number;
  readonly maxChunkBytes?: number;
  readonly creditWindowBytes?: number;
  readonly webviewVersion?: string;
  readonly capabilities?: readonly string[];
  readonly autoCredit?: boolean;
  readonly holdHello?: boolean;
}

export interface Envelope {
  readonly id: number;
  readonly port: string;
  readonly op: string;
  readonly params: Record<string, JsonValue>;
}

export interface ReceivedChunk {
  readonly id: number | null;
  readonly handle: string;
  readonly seq: number;
  readonly data: Uint8Array;
  readonly binary: boolean;
}

type Handler = (params: Record<string, JsonValue>, envelope: Envelope) => JsonValue | Promise<JsonValue>;

/** Deterministic stand-in for the Kotlin `BridgeRouter` over a WebMessagePort. */
export class MockNative implements WebMessagePort {
  onmessage: ((event: WebMessageEventLike) => void) | null = null;
  readonly requests: Envelope[] = [];
  readonly posted: (string | ArrayBuffer | Uint8Array)[] = [];
  readonly chunks: ReceivedChunk[] = [];
  readonly cancelledTargets: number[] = [];
  helloCalls = 0;
  closed = false;

  private readonly handlers = new Map<string, Handler>();
  private readonly heldChunks: { id: number; size: number }[] = [];
  private readonly options: Required<MockOptions>;

  constructor(options: MockOptions = {}) {
    this.options = {
      protocol: options.protocol ?? 1,
      binarySupported: options.binarySupported ?? true,
      maxFrameBytes: options.maxFrameBytes ?? 64 * 1024,
      maxChunkBytes: options.maxChunkBytes ?? 64 * 1024,
      creditWindowBytes: options.creditWindowBytes ?? 256 * 1024,
      webviewVersion: options.webviewVersion ?? "133.0",
      capabilities: options.capabilities ?? ["bridge", "echo", "tcp", "dns", "http", "keystore", "sqlite", "lifecycle"],
      autoCredit: options.autoCredit ?? true,
      holdHello: options.holdHello ?? false,
    };
  }

  get heldChunkCount(): number {
    return this.heldChunks.length;
  }

  on(port: string, op: string, handler: Handler): void {
    this.handlers.set(`${port}:${op}`, handler);
  }

  postMessage(message: string | ArrayBuffer | Uint8Array): void {
    if (this.closed) throw new Error("mock port is closed");
    this.posted.push(message);
    this.receive(message);
  }

  respond(id: number, result: JsonValue): void {
    this.send({ id, ok: true, result });
  }

  respondError(id: number, code: string, message: string): void {
    this.send({ id, ok: false, code, message });
  }

  sendEvent(event: string, port: string, params: Record<string, JsonValue>): void {
    this.send({ event, port, params });
  }

  sendBinary(handle: string, seq: number, payload: Uint8Array, port = "tcp"): void {
    const frame = encodeBinaryFrame({ id: null, port, handle, seq, payload });
    this.onmessage?.({ data: frame.buffer });
  }

  sendRaw(text: string): void {
    this.onmessage?.({ data: text });
  }

  releaseChunk(): void {
    const held = this.heldChunks.shift();
    if (held === undefined) throw new Error("no held chunk");
    this.respond(held.id, { accepted: held.size, credit: held.size });
  }

  releaseAll(): void {
    while (this.heldChunks.length > 0) this.releaseChunk();
  }

  private receive(message: string | ArrayBuffer | Uint8Array): void {
    if (typeof message === "string") {
      const parsed = JSON.parse(message) as Envelope;
      this.requests.push(parsed);
      this.handleEnvelope(parsed);
      return;
    }
    const frame = decodeBinaryFrame(toUint8Array(message), this.options.maxFrameBytes + 4096);
    this.chunks.push({
      id: frame.id,
      handle: frame.handle,
      seq: frame.seq,
      data: frame.payload,
      binary: true,
    });
    if (frame.id !== null) this.completeChunk(frame.id, frame.payload.length);
  }

  private handleEnvelope(envelope: Envelope): void {
    if (envelope.port === "bridge") {
      if (envelope.op === "hello") {
        this.helloCalls += 1;
        if (this.options.holdHello) return;
        this.respond(envelope.id, {
          protocol: this.options.protocol,
          bridgeVersion: "mock-1",
          webviewVersion: this.options.webviewVersion,
          capabilities: [...this.options.capabilities],
          binarySupported: this.options.binarySupported,
          maxFrameBytes: this.options.maxFrameBytes,
          maxChunkBytes: this.options.maxChunkBytes,
          creditWindowBytes: this.options.creditWindowBytes,
        });
        return;
      }
      if (envelope.op === "cancel") {
        const target = envelope.params["target"];
        if (typeof target === "number") this.cancelledTargets.push(target);
        this.respond(envelope.id, { cancelled: true });
        return;
      }
      if (envelope.op === "close") {
        this.closed = true;
        this.respond(envelope.id, { closed: true });
        return;
      }
      this.respondError(envelope.id, "E_ANDROID_CAPABILITY_DISABLED", "unsupported bridge op");
      return;
    }
    if (envelope.op === "chunk") {
      const handle = envelope.params["handle"];
      const seq = envelope.params["seq"];
      const data = envelope.params["dataBase64"];
      if (typeof handle !== "string" || typeof seq !== "number" || typeof data !== "string") {
        this.respondError(envelope.id, "E_ANDROID_BRIDGE_PROTOCOL", "malformed chunk");
        return;
      }
      const payload = decodeBase64(data);
      this.chunks.push({ id: envelope.id, handle, seq, data: payload, binary: false });
      this.completeChunk(envelope.id, payload.length);
      return;
    }
    const key = `${envelope.port}:${envelope.op}`;
    const handler = this.handlers.get(key);
    if (handler === undefined) {
      this.respondError(envelope.id, "E_ANDROID_CAPABILITY_DISABLED", `no handler for ${key}`);
      return;
    }
    try {
      void Promise.resolve(handler(envelope.params, envelope)).then(
        (result) => this.respond(envelope.id, result),
        (error: unknown) => {
          const message = error instanceof Error ? error.message : String(error);
          this.respondError(envelope.id, "E_ANDROID_INTERNAL", message);
        },
      );
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      this.respondError(envelope.id, "E_ANDROID_INTERNAL", message);
    }
  }

  private completeChunk(id: number, size: number): void {
    if (this.options.autoCredit) {
      this.respond(id, { accepted: size, credit: size });
    } else {
      this.heldChunks.push({ id, size });
    }
  }

  private send(value: unknown): void {
    this.onmessage?.({ data: JSON.stringify(value) });
  }
}

export function chunkBytes(count: number, offset = 0): Uint8Array {
  const bytes = new Uint8Array(count);
  for (let i = 0; i < count; i += 1) bytes[i] = (offset + i) & 0xff;
  return bytes;
}

export function chunkText(chunk: ReceivedChunk): string {
  return encodeBase64(chunk.data);
}
