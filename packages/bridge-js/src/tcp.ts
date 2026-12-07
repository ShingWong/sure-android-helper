// SPDX-License-Identifier: MIT

import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";
import type { JsonValue, RequestOptions, StreamEvent } from "./types.js";

export interface TcpOpenOptions {
  readonly host: string;
  readonly port: number;
  readonly tls?: boolean;
  readonly serverName?: string;
  readonly timeoutMs?: number;
  /** Only meaningful for an explicit STARTTLS upgrade on an allowlisted port. */
  readonly startTls?: boolean;
}

export interface TcpStartTlsOptions {
  readonly serverName?: string;
  readonly timeoutMs?: number;
}

function requireHandle(value: JsonValue): { handle: string; creditWindowBytes?: number } {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new BridgeError("E_ANDROID_TCP_CONNECT", "tcp open result must be an object");
  }
  const record = value as { [key: string]: JsonValue };
  const handle = record["handle"];
  if (typeof handle !== "string" || handle.length === 0) {
    throw new BridgeError("E_ANDROID_TCP_CONNECT", "tcp open result is missing a handle");
  }
  const credit = record["creditWindowBytes"];
  return {
    handle,
    ...(typeof credit === "number" && Number.isSafeInteger(credit) && credit > 0 ? { creditWindowBytes: credit } : {}),
  };
}

/** One opened TCP/TLS stream. Writes are chunked under the credit window. */
export class TcpHandle {
  private closed = false;

  constructor(
    private readonly bridge: SureAndroidBridge,
    readonly id: string,
  ) {}

  get isClosed(): boolean {
    return this.closed;
  }

  /** Write bytes; resolves after every chunk has been accepted by native. */
  async write(data: ArrayBuffer | Uint8Array, options: RequestOptions = {}): Promise<number> {
    if (this.closed) throw new BridgeError("E_ANDROID_TCP_CLOSED", "tcp handle is closed");
    return this.bridge.writeStream("tcp", this.id, data, options);
  }

  /** Upgrade the stream to TLS (STARTTLS) without losing buffered bytes. */
  async startTls(options: TcpStartTlsOptions = {}): Promise<void> {
    if (this.closed) throw new BridgeError("E_ANDROID_TCP_CLOSED", "tcp handle is closed");
    await this.bridge.request("tcp", "startTls", {
      handle: this.id,
      ...(options.serverName === undefined ? {} : { serverName: options.serverName }),
      ...(options.timeoutMs === undefined ? {} : { timeoutMs: options.timeoutMs }),
    });
  }

  /** Return inbound credit after consuming data events. */
  async credit(bytes: number): Promise<void> {
    if (this.closed) throw new BridgeError("E_ANDROID_TCP_CLOSED", "tcp handle is closed");
    if (!Number.isSafeInteger(bytes) || bytes < 0) {
      throw new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "credit bytes must be a non-negative integer");
    }
    await this.bridge.request("tcp", "credit", { handle: this.id, bytes });
  }

  /** Close the native handle. Safe to call more than once. */
  async close(): Promise<void> {
    if (this.closed) return;
    this.closed = true;
    try {
      await this.bridge.request("tcp", "close", { handle: this.id });
    } finally {
      this.bridge.closeStream(this.id);
    }
  }

  onData(handler: (event: StreamEvent) => void): () => void {
    return this.bridge.onStreamData("tcp", this.id, handler);
  }

  onClose(handler: () => void): () => void {
    return this.bridge.onStreamClose(this.id, () => {
      this.closed = true;
      handler();
    });
  }
}

export class TcpClient {
  constructor(private readonly bridge: SureAndroidBridge) {}

  async open(options: TcpOpenOptions): Promise<TcpHandle> {
    if (options.host.length === 0) throw new BridgeError("E_ANDROID_TCP_CONNECT", "host is required");
    if (!Number.isInteger(options.port) || options.port < 1 || options.port > 65535) {
      throw new BridgeError("E_ANDROID_TCP_CONNECT", "port must be between 1 and 65535");
    }
    const result = await this.bridge.request("tcp", "open", {
      host: options.host,
      port: options.port,
      tls: options.tls === true,
      ...(options.serverName === undefined ? {} : { serverName: options.serverName }),
      ...(options.timeoutMs === undefined ? {} : { timeoutMs: options.timeoutMs }),
      ...(options.startTls === undefined ? {} : { startTls: options.startTls }),
    });
    const { handle, creditWindowBytes } = requireHandle(result);
    this.bridge.openStream(handle, creditWindowBytes);
    return new TcpHandle(this.bridge, handle);
  }
}
