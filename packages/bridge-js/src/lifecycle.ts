// SPDX-License-Identifier: MIT

import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";

export interface ForegroundStartOptions {
  readonly title: string;
  readonly text: string;
  readonly id?: number;
}

/** App-shell lifecycle operations exposed by the generic runtime. */
export class LifecycleClient {
  constructor(private readonly bridge: SureAndroidBridge) {}

  async fgsStart(options: ForegroundStartOptions): Promise<void> {
    if (options.title.length === 0 || options.text.length === 0) {
      throw new BridgeError("E_ANDROID_CAPABILITY_DISABLED", "foreground notification title and text are required");
    }
    await this.bridge.request("lifecycle", "fgsStart", {
      title: options.title,
      text: options.text,
      ...(options.id === undefined ? {} : { id: options.id }),
    });
  }

  async fgsStop(): Promise<void> {
    await this.bridge.request("lifecycle", "fgsStop", {});
  }

  async setFlagSecure(enabled: boolean): Promise<void> {
    await this.bridge.request("lifecycle", "setFlagSecure", { enabled });
  }

  async openExternal(url: string): Promise<void> {
    let parsed: URL;
    try {
      parsed = new URL(url);
    } catch (error) {
      throw new BridgeError("E_ANDROID_CAPABILITY_DISABLED", "url is invalid", null, error);
    }
    if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
      throw new BridgeError("E_ANDROID_CAPABILITY_DISABLED", "only http(s) URLs may leave the WebView");
    }
    await this.bridge.request("lifecycle", "openExternal", { url: parsed.toString() });
  }
}
