// SPDX-License-Identifier: MIT
// Capability -> Android permission/component mapping. Least privilege: the base
// shell requests nothing; each entry below is opt-in by the consumer manifest.

import type { Capability, SureApkManifest } from "./schema.js";

export interface CapabilityPlan {
  readonly permissions: readonly string[];
  readonly components: readonly string[];
}

export function xmlEscape(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&apos;");
}

const NETWORK_PERMISSIONS = ["android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"];

function fgsComponent(): string {
  return [
    '        <service',
    '            android:name="com.shingwong.sure.android.ForegroundKeeperService"',
    '            android:exported="false"',
    '            android:foregroundServiceType="specialUse">',
    '            <property',
    '                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"',
    '                android:value="sure-app-host" />',
    '        </service>',
  ].join("\n");
}

function updaterComponent(): string {
  return [
    '        <provider',
    '            android:name="androidx.core.content.FileProvider"',
    '            android:authorities="${applicationId}.sureapk.fileprovider"',
    '            android:exported="false"',
    '            android:grantUriPermissions="true">',
    '            <meta-data',
    '                android:name="android.support.FILE_PROVIDER_PATHS"',
    '                android:resource="@xml/file_paths" />',
    '        </provider>',
  ].join("\n");
}

export function planCapabilities(manifest: SureApkManifest): CapabilityPlan {
  const permissions = new Set<string>();
  const components: string[] = [];

  for (const capability of manifest.capabilities) {
    switch (capability) {
      case "keystore":
      case "sqlite":
        break;
      case "tcp-tls":
      case "dns":
      case "http":
        for (const permission of NETWORK_PERMISSIONS) permissions.add(permission);
        break;
      case "foreground-service":
        permissions.add("android.permission.FOREGROUND_SERVICE");
        permissions.add("android.permission.FOREGROUND_SERVICE_SPECIAL_USE");
        permissions.add("android.permission.POST_NOTIFICATIONS");
        components.push(fgsComponent());
        break;
      case "updater":
        for (const permission of NETWORK_PERMISSIONS) permissions.add(permission);
        permissions.add("android.permission.REQUEST_INSTALL_PACKAGES");
        components.push(updaterComponent());
        break;
      default:
        // The schema enum and TypeScript union make this unreachable.
        break;
    }
  }

  return { permissions: [...permissions], components };
}

export function permissionXml(permissions: readonly string[]): string {
  return permissions
    .map((permission) => `    <uses-permission android:name="${xmlEscape(permission)}" />`)
    .join("\n");
}

export function componentXml(components: readonly string[]): string {
  return components.join("\n");
}

export const CAPABILITY_NOTES: Readonly<Record<Capability, string>> = {
  keystore: "Android Keystore AES-256-GCM; no Android permission",
  sqlite: "Bundled modern SQLite in the private app sandbox; no Android permission",
  "tcp-tls": "INTERNET + ACCESS_NETWORK_STATE; TLS-only sockets",
  dns: "INTERNET + ACCESS_NETWORK_STATE; bounded resolver",
  http: "INTERNET + ACCESS_NETWORK_STATE; bounded HTTPS fetch",
  "foreground-service": "FOREGROUND_SERVICE, SPECIAL_USE, POST_NOTIFICATIONS; specialUse service",
  updater: "INTERNET + REQUEST_INSTALL_PACKAGES; FileProvider + user-confirmed install",
};
