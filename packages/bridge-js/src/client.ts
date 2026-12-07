// SPDX-License-Identifier: MIT

import { SureAndroidBridge } from "./bridge.js";
import { DnsClient } from "./dns.js";
import { HttpClient } from "./http.js";
import { KeystoreClient } from "./keystore.js";
import { LifecycleClient } from "./lifecycle.js";
import { PluginClient } from "./plugins.js";
import { SqliteClient } from "./sqlite.js";
import { TcpClient } from "./tcp.js";
import type { BridgeOptions, WebMessagePort } from "./types.js";

/** Convenience aggregate over one WebView bridge port. */
export class SureAndroidClient {
  readonly bridge: SureAndroidBridge;
  readonly tcp: TcpClient;
  readonly dns: DnsClient;
  readonly http: HttpClient;
  readonly keystore: KeystoreClient;
  readonly sqlite: SqliteClient;
  readonly lifecycle: LifecycleClient;

  constructor(port: WebMessagePort, options: BridgeOptions = {}) {
    this.bridge = new SureAndroidBridge(port, options);
    this.tcp = new TcpClient(this.bridge);
    this.dns = new DnsClient(this.bridge);
    this.http = new HttpClient(this.bridge);
    this.keystore = new KeystoreClient(this.bridge);
    this.sqlite = new SqliteClient(this.bridge);
    this.lifecycle = new LifecycleClient(this.bridge);
  }

  plugin(name: string): PluginClient {
    return new PluginClient(this.bridge, name);
  }

  connect(): ReturnType<SureAndroidBridge["connect"]> {
    return this.bridge.connect();
  }

  close(): void {
    this.bridge.close();
  }
}
