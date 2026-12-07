#!/usr/bin/env node
// SPDX-License-Identifier: MIT
// Keep the npm-shipped schema copy byte-identical to the canonical root schema.

import { copyFileSync, mkdirSync, readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const packageRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const repositoryRoot = resolve(packageRoot, "..", "..");
const source = join(repositoryRoot, "schema", "sure-apk.schema.json");
const target = join(packageRoot, "schema", "sure-apk.schema.json");

mkdirSync(dirname(target), { recursive: true });
copyFileSync(source, target);

const left = readFileSync(source);
const right = readFileSync(target);
if (!left.equals(right)) {
  console.error("schema copy is not byte-identical");
  process.exit(1);
}
console.log("schema: synced packages/cli/schema/sure-apk.schema.json");
