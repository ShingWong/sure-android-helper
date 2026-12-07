// SPDX-License-Identifier: MIT

import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";
import type { JsonValue } from "./types.js";

export type DnsRecordType = "A" | "AAAA" | "MX" | "SRV" | "TXT";

export interface DnsLookupOptions {
  readonly name: string;
  readonly type?: DnsRecordType;
  readonly timeoutMs?: number;
}

export interface DnsRecord {
  readonly type: string;
  readonly value: string;
  readonly ttl?: number;
  readonly priority?: number;
  readonly weight?: number;
  readonly port?: number;
}

function recordFrom(value: JsonValue): DnsRecord {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new BridgeError("E_ANDROID_DNS_FAILED", "dns record must be an object");
  }
  const record = value as { [key: string]: JsonValue };
  const type = record["type"];
  const text = record["value"];
  if (typeof type !== "string" || typeof text !== "string") {
    throw new BridgeError("E_ANDROID_DNS_FAILED", "dns record is missing type or value");
  }
  const numberField = (key: string): number | undefined => {
    const item = record[key];
    return typeof item === "number" && Number.isFinite(item) ? item : undefined;
  };
  return {
    type,
    value: text,
    ...(numberField("ttl") === undefined ? {} : { ttl: numberField("ttl") }),
    ...(numberField("priority") === undefined ? {} : { priority: numberField("priority") }),
    ...(numberField("weight") === undefined ? {} : { weight: numberField("weight") }),
    ...(numberField("port") === undefined ? {} : { port: numberField("port") }),
  };
}

export class DnsClient {
  constructor(private readonly bridge: SureAndroidBridge) {}

  async lookup(options: DnsLookupOptions): Promise<DnsRecord[]> {
    if (options.name.length === 0) throw new BridgeError("E_ANDROID_DNS_FAILED", "name is required");
    const result = await this.bridge.request("dns", "lookup", {
      name: options.name,
      type: options.type ?? "A",
      ...(options.timeoutMs === undefined ? {} : { timeoutMs: options.timeoutMs }),
    });
    if (typeof result !== "object" || result === null || Array.isArray(result)) {
      throw new BridgeError("E_ANDROID_DNS_FAILED", "dns result must be an object");
    }
    const records = (result as { [key: string]: JsonValue })["records"];
    if (!Array.isArray(records)) throw new BridgeError("E_ANDROID_DNS_FAILED", "dns result is missing records");
    return records.map((item) => recordFrom(item));
  }
}
