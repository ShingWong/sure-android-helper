// SPDX-License-Identifier: MIT

import { SureAndroidBridge } from "./bridge.js";
import { BridgeError } from "./errors.js";
import type { JsonValue } from "./types.js";

export type SqliteValue = JsonValue;

export interface SqliteStatement {
  readonly sql: string;
  readonly params?: readonly SqliteValue[];
}

export interface SqliteExecResult {
  readonly columns: readonly string[];
  readonly rows: readonly (readonly SqliteValue[])[];
  readonly changes: number;
  readonly lastInsertRowId: number | null;
}

function parseExecResult(value: JsonValue): SqliteExecResult {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    throw new BridgeError("E_ANDROID_SQLITE", "sqlite exec result must be an object");
  }
  const record = value as { [key: string]: JsonValue };
  const columnsValue = record["columns"];
  const rowsValue = record["rows"];
  const changesValue = record["changes"];
  const insertIdValue = record["lastInsertRowId"];
  const columns = Array.isArray(columnsValue)
    ? columnsValue.filter((item): item is string => typeof item === "string")
    : [];
  const rows = Array.isArray(rowsValue)
    ? rowsValue.map((row) => (Array.isArray(row) ? row : []))
    : [];
  return {
    columns,
    rows,
    changes: typeof changesValue === "number" && Number.isFinite(changesValue) ? changesValue : 0,
    lastInsertRowId:
      typeof insertIdValue === "number" && Number.isSafeInteger(insertIdValue) ? insertIdValue : null,
  };
}

export class SqliteClient {
  constructor(private readonly bridge: SureAndroidBridge) {}

  async open(name: string): Promise<string> {
    if (name.length === 0 || name.length > 256) {
      throw new BridgeError("E_ANDROID_SQLITE", "database name must be 1..256 characters");
    }
    const result = await this.bridge.request("sqlite", "open", { name });
    if (typeof result !== "object" || result === null || Array.isArray(result)) {
      throw new BridgeError("E_ANDROID_SQLITE", "sqlite open result must be an object");
    }
    const handle = (result as { [key: string]: JsonValue })["handle"];
    if (typeof handle !== "string" || handle.length === 0) {
      throw new BridgeError("E_ANDROID_SQLITE", "sqlite open result is missing a handle");
    }
    return handle;
  }

  async exec(handle: string, sql: string, params: readonly SqliteValue[] = []): Promise<SqliteExecResult> {
    const result = await this.bridge.request("sqlite", "exec", { handle, sql, params: [...params] });
    return parseExecResult(result);
  }

  async batch(handle: string, statements: readonly SqliteStatement[]): Promise<readonly SqliteExecResult[]> {
    const result = await this.bridge.request("sqlite", "batch", {
      handle,
      statements: statements.map((statement) => ({
        sql: statement.sql,
        params: statement.params === undefined ? [] : [...statement.params],
      })),
    });
    if (typeof result !== "object" || result === null || Array.isArray(result)) {
      throw new BridgeError("E_ANDROID_SQLITE", "sqlite batch result must be an object");
    }
    const results = (result as { [key: string]: JsonValue })["results"];
    if (!Array.isArray(results)) throw new BridgeError("E_ANDROID_SQLITE", "sqlite batch result is missing results");
    return results.map((item) => parseExecResult(item));
  }

  async close(handle: string): Promise<void> {
    await this.bridge.request("sqlite", "close", { handle });
  }
}
