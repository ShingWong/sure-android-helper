// SPDX-License-Identifier: MIT

import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";
import type { JsonValue, RequestOptions } from "./types.js";

const PLUGIN_NAME = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;

/** Typed adapter over a consumer-owned `plugin:<name>` native module. */
export class PluginClient {
  constructor(
    private readonly bridge: SureAndroidBridge,
    readonly name: string,
  ) {
    if (!PLUGIN_NAME.test(name)) {
      throw new BridgeError("E_ANDROID_CAPABILITY_DISABLED", "plugin name is invalid");
    }
  }

  request(op: string, params: JsonValue = {}, options: RequestOptions = {}): Promise<JsonValue> {
    if (op.length === 0 || op.length > 128) {
      return Promise.reject(new BridgeError("E_ANDROID_BRIDGE_PROTOCOL", "plugin op is invalid"));
    }
    return this.bridge.request(`plugin:${this.name}`, op, params, options);
  }
}
