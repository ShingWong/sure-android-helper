// SPDX-License-Identifier: MIT

import { decodeBase64, encodeBase64 } from "./base64.js";
import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";
import type { JsonValue } from "./types.js";

/** Generic secret store. Values are opaque bytes to this SDK. */
export class KeystoreClient {
  constructor(private readonly bridge: SureAndroidBridge) {}

  async get(name: string): Promise<Uint8Array | null> {
    requireName(name);
    const result = await this.bridge.request("keystore", "get", { name });
    if (typeof result !== "object" || result === null || Array.isArray(result)) {
      throw new BridgeError("E_ANDROID_KEYSTORE", "keystore get result must be an object");
    }
    const value = (result as { [key: string]: JsonValue })["valueBase64"];
    if (value === null || value === undefined) return null;
    if (typeof value !== "string") throw new BridgeError("E_ANDROID_KEYSTORE", "keystore value is invalid");
    return decodeBase64(value);
  }

  async set(name: string, value: ArrayBuffer | Uint8Array): Promise<void> {
    requireName(name);
    const bytes = value instanceof Uint8Array ? value : new Uint8Array(value.slice(0));
    await this.bridge.request("keystore", "set", { name, valueBase64: encodeBase64(bytes) });
  }

  async delete(name: string): Promise<boolean> {
    requireName(name);
    const result = await this.bridge.request("keystore", "delete", { name });
    if (typeof result !== "object" || result === null || Array.isArray(result)) return false;
    return (result as { [key: string]: JsonValue })["deleted"] === true;
  }

  async clear(): Promise<void> {
    await this.bridge.request("keystore", "clear", {});
  }
}

function requireName(name: string): void {
  if (name.length === 0 || name.length > 256) {
    throw new BridgeError("E_ANDROID_KEYSTORE", "secret name must be 1..256 characters");
  }
}
