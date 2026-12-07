// SPDX-License-Identifier: MIT
// Hydrate the neutral Gradle template from a consumer manifest. No product name
// or product path is baked into the template or this code.

import { existsSync, readFileSync, rmSync } from "node:fs";
import { join, relative, resolve } from "node:path";

import { componentXml, permissionXml, planCapabilities, xmlEscape } from "./capabilities.js";
import { fail } from "./errors.js";
import type { SureApkManifest } from "./schema.js";
import type { DerivedVersion } from "./version.js";
import { copyFile, copyTree, findUp, packageRoot, resolveInside, walkFiles, writeJson, writeText } from "./util.js";

export interface HydrateOptions {
  readonly manifest: SureApkManifest;
  readonly manifestDir: string;
  readonly workDir: string;
  readonly version: DerivedVersion;
  readonly runtimeDir?: string;
  readonly templateDir?: string;
  readonly force?: boolean;
}

export interface BuildPlan {
  readonly appName: string;
  readonly appId: string;
  readonly versionName: string;
  readonly versionCode: number;
  readonly minSdk: number;
  readonly compileSdk: number;
  readonly targetSdk: number;
  readonly abiFilters: readonly string[];
  readonly capabilities: readonly string[];
  readonly permissions: readonly string[];
  readonly components: number;
  readonly assets: number;
  readonly runtimeDir: string;
  readonly templateDir: string;
  readonly workDir: string;
  readonly apkPath: string;
}

export interface HydratedProject {
  readonly workDir: string;
  readonly runtimeDir: string;
  readonly plan: BuildPlan;
}

const GENERATED_MARKER = ".sure-apk-generated";

export function resolveTemplateDir(explicit?: string): string {  if (explicit !== undefined) {
    const absolute = resolve(explicit);
    if (!existsSync(join(absolute, "settings.gradle.kts.tmpl"))) {
      fail("E_ANDROID_CLI_IO", `template directory has no settings.gradle.kts.tmpl: ${absolute}`);
    }
    return absolute;
  }
  const bundled = join(packageRoot(), "template");
  if (existsSync(join(bundled, "settings.gradle.kts.tmpl"))) return bundled;
  const root = findUp(packageRoot(), "template/settings.gradle.kts.tmpl");
  if (root === undefined) fail("E_ANDROID_CLI_IO", "cannot locate the Gradle app template");
  return join(root, "template");
}

export function resolveRuntimeDir(explicit?: string, env: NodeJS.ProcessEnv = process.env): string {
  const candidate = explicit ?? env["SURE_ANDROID_RUNTIME"];
  if (candidate !== undefined && candidate.length > 0) {
    const absolute = resolve(candidate);
    if (!existsSync(join(absolute, "build.gradle.kts"))) {
      fail("E_ANDROID_CLI_IO", `runtime directory has no build.gradle.kts: ${absolute}`);
    }
    return absolute;
  }
  const sibling = resolve(packageRoot(), "..", "android-runtime");
  if (existsSync(join(sibling, "build.gradle.kts"))) return sibling;
  const root = findUp(packageRoot(), "packages/android-runtime/build.gradle.kts");
  if (root === undefined) fail("E_ANDROID_CLI_IO", "cannot locate packages/android-runtime");
  return join(root, "packages", "android-runtime");
}

export function validateAssets(manifest: SureApkManifest, manifestDir: string): void {
  const assetsDir = resolveInside(manifestDir, manifest.assetsDir);
  if (!existsSync(assetsDir)) {
    fail("E_ANDROID_MANIFEST_INVALID", `assetsDir does not exist: ${manifest.assetsDir}`);
  }
  for (const relativePath of manifest.requiredAssets) {
    if (!existsSync(resolveInside(assetsDir, relativePath))) {
      fail("E_ANDROID_MANIFEST_INVALID", `required asset is missing: ${relativePath}`);
    }
  }
  if (manifest.icon !== undefined && !existsSync(resolveInside(manifestDir, manifest.icon))) {
    fail("E_ANDROID_MANIFEST_INVALID", `icon is missing: ${manifest.icon}`);
  }
}

function hydrateText(text: string, tokens: Readonly<Record<string, string>>): string {
  let output = text;
  for (const [key, value] of Object.entries(tokens)) {
    output = output.split(`{{${key}}}`).join(value);
  }
  const leftover = /\{\{[A-Z0-9_]+\}\}/.exec(output);
  if (leftover !== null) fail("E_ANDROID_CLI_IO", `unfilled template placeholder ${leftover[0]}`);
  return output;
}

function gradleString(value: string): string {
  return value.replaceAll("\\", "/").replaceAll('"', '\\"');
}

function prepareWorkDir(workDir: string, force: boolean): void {
  if (!existsSync(workDir)) return;
  const marker = join(workDir, GENERATED_MARKER);
  if (!existsSync(marker) && !force) {
    fail("E_ANDROID_CLI_IO", `refusing to overwrite a non-generated work directory: ${workDir}`);
  }
  // Remove only a directory this tool previously generated, or an explicitly
  // forced one. Never delete an arbitrary consumer directory.
  rmSync(workDir, { recursive: true, force: true });
}

export function hydrateProject(options: HydrateOptions): HydratedProject {
  const templateDir = resolveTemplateDir(options.templateDir);
  const runtimeDir = resolveRuntimeDir(options.runtimeDir);
  const workDir = resolve(options.workDir);
  prepareWorkDir(workDir, options.force === true);

  const capabilities = planCapabilities(options.manifest);
  const iconAttribute =
    options.manifest.icon === undefined ? "" : '\n        android:icon="@drawable/ic_sure_launcher"';
  const tokens: Record<string, string> = {
    APP_ID: options.manifest.appId,
    APP_NAME: xmlEscape(options.manifest.appName),
    VERSION_NAME: options.version.versionName,
    VERSION_CODE: String(options.version.versionCode),
    MIN_SDK: String(options.manifest.minSdk),
    COMPILE_SDK: String(options.manifest.compileSdk),
    TARGET_SDK: String(options.manifest.targetSdk),
    ABI_FILTERS: options.manifest.abiFilters.map((abi) => `"${abi}"`).join(", "),
    CAPABILITIES: options.manifest.capabilities.map((capability) => `"${capability}"`).join(", "),
    PERMISSIONS: permissionXml(capabilities.permissions),
    COMPONENTS: componentXml(capabilities.components),
    RUNTIME_DIR: gradleString(relative(workDir, runtimeDir)),
    ICON_ATTRIBUTE: iconAttribute,
  };

  for (const entry of walkFiles(templateDir)) {
    const templateRelative = relative(templateDir, entry.absolute).split("\\").join("/");
    const hydratedRelative = templateRelative
      .replaceAll("__PACKAGE_PATH__", options.manifest.appId.replaceAll(".", "/"))
      .replace(/\.tmpl$/, "");
    const target = join(workDir, hydratedRelative);
    if (templateRelative.endsWith(".tmpl")) {
      writeText(target, hydrateText(readFileSync(entry.absolute, "utf8"), tokens));
    } else {
      copyFile(entry.absolute, target);
    }
  }

  const wrapperRoot = findUp(packageRoot(), "gradlew");
  if (wrapperRoot !== undefined) {
    for (const file of ["gradlew", "gradlew.bat"]) {
      const source = join(wrapperRoot, file);
      if (existsSync(source)) copyFile(source, join(workDir, file));
    }
    const wrapperJar = join(wrapperRoot, "gradle", "wrapper", "gradle-wrapper.jar");
    if (existsSync(wrapperJar)) copyFile(wrapperJar, join(workDir, "gradle", "wrapper", "gradle-wrapper.jar"));
    const verification = join(wrapperRoot, "gradle", "verification-metadata.xml");
    if (existsSync(verification)) {
      const target = join(workDir, "gradle", "verification-metadata.xml");
      let metadata = readFileSync(verification, "utf8");
      // The root build only applies the Android *library* plugin. A generated
      // app also applies com.android.application, whose pinned plugin marker
      // needs its own verified checksum. Add it to the hydrated copy only; the
      // repository's canonical metadata file is owned by the runtime branch.
      const applicationMarker = 'name="com.android.application.gradle.plugin"';
      if (!metadata.includes(applicationMarker)) {
        const entry = [
          '      <component group="com.android.application" name="com.android.application.gradle.plugin" version="8.10.1">',
          '         <artifact name="com.android.application.gradle.plugin-8.10.1.pom">',
          '            <sha256 value="a927ebe2a8a68ddc8a698377e6b1952cc6ca844c78622768780fa6b0d7ca75bd" origin="Generated by Gradle"/>',
          "         </artifact>",
          "      </component>",
          "",
        ].join("\n");
        if (!metadata.includes("</components>")) {
          fail("E_ANDROID_CLI_IO", "Gradle verification metadata has no </components> section");
        }
        metadata = metadata.replace("</components>", `${entry}</components>`);
      }
      writeText(target, metadata);
    }
  }

  writeText(join(workDir, GENERATED_MARKER), "generated by sure-apk\n");

  const assetsSource = resolveInside(options.manifestDir, options.manifest.assetsDir);
  const assetsTarget = join(workDir, "app", "src", "main", "assets");
  copyTree(assetsSource, assetsTarget);
  if (!existsSync(join(assetsSource, "placeholder.txt"))) {
    rmSync(join(assetsTarget, "placeholder.txt"), { force: true });
  }

  if (options.manifest.icon !== undefined) {
    const iconSource = resolveInside(options.manifestDir, options.manifest.icon);
    if (!existsSync(iconSource)) {
      fail("E_ANDROID_MANIFEST_INVALID", `icon does not exist: ${options.manifest.icon}`);
    }
    copyFile(iconSource, join(workDir, "app", "src", "main", "res", "drawable", "ic_sure_launcher.png"));
  }

  const config = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<!-- SPDX-License-Identifier: MIT -->",
    "<!-- Generated by sure-apk from sure-apk.json. Do not edit. -->",
    "<resources>",
    `    <string name="sure_apk_app_name" translatable="false">${xmlEscape(options.manifest.appName)}</string>`,
    `    <bool name="sure_apk_flag_secure">${options.manifest.flagSecure === "sensitive" ? "true" : "false"}</bool>`,
    `    <string name="sure_apk_update_url" translatable="false">${xmlEscape(options.manifest.updateUrl ?? "")}</string>`,
    "</resources>",
    "",
  ].join("\n");
  writeText(join(workDir, "app", "src", "main", "res", "values", "sure_apk_config.xml"), config);

  const apkPath = join(workDir, "app", "build", "outputs", "apk", "release", "app-release-unsigned.apk");
  const plan: BuildPlan = {
    appName: options.manifest.appName,
    appId: options.manifest.appId,
    versionName: options.version.versionName,
    versionCode: options.version.versionCode,
    minSdk: options.manifest.minSdk,
    compileSdk: options.manifest.compileSdk,
    targetSdk: options.manifest.targetSdk,
    abiFilters: options.manifest.abiFilters,
    capabilities: options.manifest.capabilities,
    permissions: capabilities.permissions,
    components: capabilities.components.length,
    assets: walkFiles(assetsTarget).length,
    runtimeDir,
    templateDir,
    workDir,
    apkPath,
  };
  writeJson(join(workDir, "sure-apk-build-plan.json"), plan);
  return { workDir, runtimeDir, plan };
}
