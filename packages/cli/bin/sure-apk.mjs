#!/usr/bin/env node
// SPDX-License-Identifier: MIT

import { runCli } from "../dist/src/index.js";

process.exitCode = await runCli(process.argv.slice(2));
