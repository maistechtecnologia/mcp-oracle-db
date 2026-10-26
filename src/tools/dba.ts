import { randomUUID } from "node:crypto";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import oracledb from "oracledb";
import { withConnection } from "../connection.js";
import { classifySQL } from "../utils/sql-guard.js";
import { OracleConfig } from "../utils/config.js";
import { connectionParam, errorResult, jsonResult, resolveConnection, safe } from "./helpers.js";
import { trimTrailingSemicolon } from "./query.js";

const OBJECT_OPTS = { outFormat: oracledb.OUT_FORMAT_OBJECT };

export function registerDBATools(server: McpServer, config: OracleConfig): void {
  const connection = connectionParam(config.connections);

  server.registerTool("explain_plan", {
    title: "Explain Plan",
    description: "Generate the execution plan for a SELECT or DML statement (the statement itself is not executed)",
    inputSchema: z.object({
      connection,
      sql: z.string().describe("SQL statement to analyze"),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    const kind = classifySQL(args.sql);
    if (kind !== "read" && kind !== "write") {
      return errorResult("explain_plan only accepts SELECT, WITH, INSERT, UPDATE, DELETE, or MERGE statements.");
    }

    return withConnection(conn.name, async (db) => {
      // PLAN_TABLE is a session-private temporary table; a unique id keeps plans from mixing.
      const statementId = randomUUID().slice(0, 30);
      await db.execute(`EXPLAIN PLAN SET STATEMENT_ID = '${statementId}' FOR ${trimTrailingSemicolon(args.sql)}`);
      const result = await db.execute<{ PLAN_TABLE_OUTPUT: string }>(
        `SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE', :statement_id, 'TYPICAL'))`,
        { statement_id: statementId },
        OBJECT_OPTS
      );
      await db.rollback();
      return {
        content: [{
          type: "text" as const,
          text: `-- connection: ${conn.name}\n${(result.rows ?? []).map((r) => r.PLAN_TABLE_OUTPUT).join("\n")}`,
        }],
      };
    });
  }));

  server.registerTool("session_info", {
    title: "Session Info",
    description: "Get information about the current database session, database name, and version",
    inputSchema: z.object({ connection }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    return withConnection(conn.name, async (db) => {
      // SYS_CONTEXT works without V$ privileges, unlike V$SESSION / V$INSTANCE.
      const result = await db.execute<Record<string, unknown>>(
        `SELECT SYS_CONTEXT('USERENV', 'SESSION_USER') AS session_user,
                SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') AS current_schema,
                SYS_CONTEXT('USERENV', 'SID') AS sid,
                SYS_CONTEXT('USERENV', 'DB_NAME') AS db_name,
                SYS_CONTEXT('USERENV', 'CON_NAME') AS container,
                SYS_CONTEXT('USERENV', 'SERVICE_NAME') AS service_name,
                SYS_CONTEXT('USERENV', 'SERVER_HOST') AS server_host
         FROM dual`,
        [],
        OBJECT_OPTS
      );
      return jsonResult(conn.name, {
        session: result.rows?.[0] ?? {},
        dbVersion: db.oracleServerVersionString,
      });
    });
  }));

  server.registerTool("active_sessions", {
    title: "Active Sessions",
    description: "List active user sessions (V$SESSION). Requires SELECT_CATALOG_ROLE or equivalent.",
    inputSchema: z.object({ connection }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    return withConnection(conn.name, async (db) => {
      const result = await db.execute(
        `SELECT sid, serial#, username, status, osuser, machine, program,
                sql_id, event, wait_class, seconds_in_wait, logon_time
         FROM v$session
         WHERE type = 'USER' AND status = 'ACTIVE'
         ORDER BY logon_time`,
        [],
        OBJECT_OPTS
      );
      return jsonResult(conn.name, { sessions: result.rows });
    });
  }));

  server.registerTool("locks", {
    title: "Database Locks",
    description: "Show active locks and blocking sessions (V$LOCK). Requires SELECT_CATALOG_ROLE or equivalent.",
    inputSchema: z.object({ connection }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    return withConnection(conn.name, async (db) => {
      const result = await db.execute(
        `SELECT
           l.sid AS holding_sid,
           s.username AS holding_user,
           s.program AS holding_program,
           l.type AS lock_type,
           l.lmode AS lock_mode,
           l.request,
           o.owner AS object_owner,
           o.object_name,
           o.object_type,
           bl.sid AS blocked_sid
         FROM v$lock l
         JOIN v$session s ON l.sid = s.sid
         LEFT JOIN all_objects o ON l.type = 'TM' AND l.id1 = o.object_id
         LEFT JOIN v$lock bl ON l.id1 = bl.id1 AND l.id2 = bl.id2 AND bl.request > 0 AND l.lmode > 0
         WHERE (l.lmode > 0 OR l.request > 0) AND l.type IN ('TM', 'TX', 'UL')
         ORDER BY l.sid`,
        [],
        OBJECT_OPTS
      );
      return jsonResult(conn.name, { locks: result.rows });
    });
  }));
}
