import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import { withConnection } from "../connection.js";
import { isWriteSQL, isDDL } from "../utils/sql-guard.js";
import { OracleConfig } from "../utils/config.js";
import { bindsParam, connectionParam, errorResult, jsonResult, resolveConnection, safe } from "./helpers.js";
import { trimTrailingSemicolon } from "./query.js";

/** Registers write tools, restricted to connections configured with mode "readwrite". Registers nothing if there are none. */
export function registerWriteTools(server: McpServer, config: OracleConfig): void {
  const writable = config.connections.filter((c) => c.mode === "readwrite");
  if (writable.length === 0) return;

  server.registerTool("execute", {
    title: "Execute DML",
    description: "Execute an INSERT, UPDATE, DELETE, or MERGE statement. Only available on readwrite connections. Auto-commits on success.",
    inputSchema: z.object({
      connection: connectionParam(writable, config.connections),
      sql: z.string().describe("DML SQL statement (INSERT, UPDATE, DELETE, MERGE)"),
      binds: bindsParam,
    }),
    annotations: { readOnlyHint: false, destructiveHint: true, openWorldHint: true },
  }, safe(async ({ connection, sql, binds }) => {
    const conn = resolveConnection(connection, writable, config.connections);
    if (!isWriteSQL(sql)) {
      return errorResult("Only INSERT, UPDATE, DELETE, MERGE statements are allowed. Use 'query' for SELECT or 'ddl' for DDL.");
    }

    return withConnection(conn.name, async (db) => {
      const result = await db.execute(trimTrailingSemicolon(sql), binds ?? {}, { autoCommit: true });
      return jsonResult(conn.name, { rowsAffected: result.rowsAffected });
    });
  }));

  server.registerTool("ddl", {
    title: "Execute DDL",
    description: "Execute a DDL statement (CREATE, ALTER, DROP, TRUNCATE, RENAME, COMMENT, GRANT, REVOKE). Only available on readwrite connections. DDL commits implicitly.",
    inputSchema: z.object({
      connection: connectionParam(writable, config.connections),
      sql: z.string().describe("DDL SQL statement"),
    }),
    annotations: { readOnlyHint: false, destructiveHint: true, openWorldHint: true },
  }, safe(async ({ connection, sql }) => {
    const conn = resolveConnection(connection, writable, config.connections);
    if (!isDDL(sql)) {
      return errorResult("Only DDL statements (CREATE, ALTER, DROP, TRUNCATE, RENAME, COMMENT, GRANT, REVOKE) are allowed.");
    }

    return withConnection(conn.name, async (db) => {
      await db.execute(sql);
      return jsonResult(conn.name, {
        status: "success",
        statement: `${sql.trimStart().split(/\s+/).slice(0, 3).join(" ")}...`,
      });
    });
  }));
}
