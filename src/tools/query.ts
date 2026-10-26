import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import oracledb from "oracledb";
import { withConnection } from "../connection.js";
import { checkReadOnlySQL } from "../utils/sql-guard.js";
import { OracleConfig } from "../utils/config.js";
import { bindsParam, connectionParam, errorResult, jsonResult, resolveConnection, safe } from "./helpers.js";

/** Removes a trailing ";" that clients often add; node-oracledb rejects it for SQL statements. */
export function trimTrailingSemicolon(sql: string): string {
  return sql.replace(/;\s*$/, "");
}

export function registerQueryTools(server: McpServer, config: OracleConfig): void {
  server.registerTool("query", {
    title: "Execute Query",
    description: `Execute a SELECT query against the Oracle database. Returns columns and rows as JSON. Results are capped at ${config.maxRows} rows; "truncated": true means more rows exist.`,
    inputSchema: z.object({
      connection: connectionParam(config.connections),
      sql: z.string().describe("SQL SELECT (or WITH) query to execute"),
      binds: bindsParam,
      max_rows: z.number().int().positive().optional().describe(`Maximum number of rows to return (max ${config.maxRows})`),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async ({ connection, sql, binds, max_rows }) => {
    const conn = resolveConnection(connection, config.connections);
    const rejection = checkReadOnlySQL(sql);
    if (rejection) {
      return errorResult(`${rejection} Use 'execute' or 'ddl' for write operations.`);
    }

    const limit = Math.min(max_rows ?? config.maxRows, config.maxRows);
    return withConnection(conn.name, async (db) => {
      // Fetch one extra row to tell the caller whether the result was cut off.
      const result = await db.execute<Record<string, unknown>>(trimTrailingSemicolon(sql), binds ?? {}, {
        outFormat: oracledb.OUT_FORMAT_OBJECT,
        maxRows: limit + 1,
      });
      const rows = result.rows ?? [];
      const truncated = rows.length > limit;
      return jsonResult(conn.name, {
        columns: result.metaData?.map((col) => col.name),
        rows: truncated ? rows.slice(0, limit) : rows,
        rowCount: Math.min(rows.length, limit),
        truncated,
      });
    });
  }));
}
