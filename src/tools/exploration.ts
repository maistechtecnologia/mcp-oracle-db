import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import oracledb from "oracledb";
import { withConnection } from "../connection.js";
import { OracleConfig } from "../utils/config.js";
import { ToolError, connectionParam, jsonResult, normalizeIdentifier, resolveConnection, safe } from "./helpers.js";

const OBJECT_OPTS = { outFormat: oracledb.OUT_FORMAT_OBJECT };
const SEARCH_LIMIT = 200;

const DDL_OBJECT_TYPES = [
  "TABLE",
  "VIEW",
  "MATERIALIZED_VIEW",
  "INDEX",
  "SEQUENCE",
  "SYNONYM",
  "TRIGGER",
  "PROCEDURE",
  "FUNCTION",
  "PACKAGE",
  "PACKAGE_SPEC",
  "PACKAGE_BODY",
  "TYPE",
] as const;

/** Turns user input into a LIKE pattern: plain text matches as a substring, % and _ work as wildcards. */
function toLikePattern(text: string): string {
  const upper = text.trim().toUpperCase();
  return upper.includes("%") || upper.includes("_") ? upper : `%${upper}%`;
}

export function registerExplorationTools(server: McpServer, config: OracleConfig): void {
  const connection = connectionParam(config.connections);

  server.registerTool("list_connections", {
    title: "List Connections",
    description: "List the configured Oracle connections (name, mode, description). Use the name as the 'connection' argument of other tools.",
    inputSchema: z.object({}),
    annotations: { readOnlyHint: true, openWorldHint: false },
  }, async () => ({
    content: [{
      type: "text" as const,
      text: JSON.stringify(
        config.connections.map((c) => ({
          name: c.name,
          mode: c.mode,
          user: c.user,
          connectionString: c.connectionString,
          description: c.description,
        })),
        null,
        2
      ),
    }],
  }));

  server.registerTool("list_schemas", {
    title: "List Schemas",
    description: "List all accessible schemas in the Oracle database",
    inputSchema: z.object({ connection }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    return withConnection(conn.name, async (db) => {
      const result = await db.execute<{ USERNAME: string }>(
        `SELECT username FROM all_users ORDER BY username`,
        [],
        OBJECT_OPTS
      );
      return jsonResult(conn.name, { schemas: (result.rows ?? []).map((r) => r.USERNAME) });
    });
  }));

  server.registerTool("list_tables", {
    title: "List Tables",
    description: "List tables, views, and materialized views in a schema, with estimated row counts and comments",
    inputSchema: z.object({
      connection,
      schema: z.string().describe("Schema/owner name"),
      filter: z.string().optional().describe("Only objects whose name contains this text (% and _ wildcards allowed)"),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    return withConnection(conn.name, async (db) => {
      const result = await db.execute(
        `SELECT o.object_name, o.object_type, t.num_rows, c.comments
         FROM all_objects o
         LEFT JOIN all_tables t
           ON t.owner = o.owner AND t.table_name = o.object_name AND o.object_type = 'TABLE'
         LEFT JOIN all_tab_comments c
           ON c.owner = o.owner AND c.table_name = o.object_name AND o.object_type IN ('TABLE', 'VIEW')
         WHERE o.owner = :owner
           AND o.object_type IN ('TABLE', 'VIEW', 'MATERIALIZED VIEW')
           AND o.object_name NOT LIKE 'BIN$%'
           AND (:filter IS NULL OR o.object_name LIKE :filter)
         ORDER BY o.object_type, o.object_name`,
        { owner: normalizeIdentifier(args.schema), filter: args.filter ? toLikePattern(args.filter) : null },
        OBJECT_OPTS
      );
      return jsonResult(conn.name, { objects: result.rows });
    });
  }));

  server.registerTool("describe_table", {
    title: "Describe Table",
    description: "Show columns (with comments), primary key, foreign keys, and indexes for a table or view",
    inputSchema: z.object({
      connection,
      schema: z.string().describe("Schema/owner name"),
      table: z.string().describe('Table or view name (wrap in double quotes for case-sensitive names, e.g. "MyTable")'),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    const binds = { owner: normalizeIdentifier(args.schema), table_name: normalizeIdentifier(args.table) };

    return withConnection(conn.name, async (db) => {
      const columns = await db.execute(
        `SELECT c.column_name, c.data_type, c.data_length, c.data_precision, c.data_scale, c.nullable, cc.comments
         FROM all_tab_columns c
         LEFT JOIN all_col_comments cc
           ON cc.owner = c.owner AND cc.table_name = c.table_name AND cc.column_name = c.column_name
         WHERE c.owner = :owner AND c.table_name = :table_name
         ORDER BY c.column_id`,
        binds,
        OBJECT_OPTS
      );
      if (!columns.rows?.length) {
        throw new ToolError(`Table or view ${binds.owner}.${binds.table_name} not found, or the user has no access to it.`);
      }

      const tableComment = await db.execute<{ COMMENTS: string | null }>(
        `SELECT comments FROM all_tab_comments WHERE owner = :owner AND table_name = :table_name`,
        binds,
        OBJECT_OPTS
      );

      const pks = await db.execute<{ COLUMN_NAME: string }>(
        `SELECT cols.column_name
         FROM all_constraints cons
         JOIN all_cons_columns cols ON cons.constraint_name = cols.constraint_name AND cons.owner = cols.owner
         WHERE cons.owner = :owner AND cons.table_name = :table_name AND cons.constraint_type = 'P'
         ORDER BY cols.position`,
        binds,
        OBJECT_OPTS
      );

      const fks = await db.execute(
        `SELECT cons.constraint_name, cols.column_name, r_cons.owner AS ref_owner,
                r_cons.table_name AS ref_table, r_cols.column_name AS ref_column
         FROM all_constraints cons
         JOIN all_cons_columns cols ON cons.constraint_name = cols.constraint_name AND cons.owner = cols.owner
         JOIN all_constraints r_cons ON cons.r_constraint_name = r_cons.constraint_name AND cons.r_owner = r_cons.owner
         JOIN all_cons_columns r_cols ON r_cons.constraint_name = r_cols.constraint_name AND r_cons.owner = r_cols.owner AND cols.position = r_cols.position
         WHERE cons.owner = :owner AND cons.table_name = :table_name AND cons.constraint_type = 'R'
         ORDER BY cons.constraint_name, cols.position`,
        binds,
        OBJECT_OPTS
      );

      const indexes = await db.execute(
        `SELECT i.index_name, i.uniqueness, LISTAGG(ic.column_name, ', ') WITHIN GROUP (ORDER BY ic.column_position) AS columns
         FROM all_indexes i
         JOIN all_ind_columns ic ON i.index_name = ic.index_name AND i.owner = ic.index_owner
         WHERE i.table_owner = :owner AND i.table_name = :table_name
         GROUP BY i.index_name, i.uniqueness
         ORDER BY i.index_name`,
        binds,
        OBJECT_OPTS
      );

      return jsonResult(conn.name, {
        table: `${binds.owner}.${binds.table_name}`,
        comment: tableComment.rows?.[0]?.COMMENTS ?? null,
        columns: columns.rows,
        primaryKey: (pks.rows ?? []).map((r) => r.COLUMN_NAME),
        foreignKeys: fks.rows,
        indexes: indexes.rows,
      });
    });
  }));

  server.registerTool("search_objects", {
    title: "Search Objects",
    description: `Find database objects (tables, views, procedures, packages, ...) by name across schemas. Returns up to ${SEARCH_LIMIT} matches.`,
    inputSchema: z.object({
      connection,
      name: z.string().describe("Text contained in the object name (% and _ wildcards allowed)"),
      schema: z.string().optional().describe("Restrict to this schema/owner"),
      object_type: z.string().optional().describe("Restrict to this type, e.g. TABLE, VIEW, PACKAGE, PROCEDURE"),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    return withConnection(conn.name, async (db) => {
      const result = await db.execute<Record<string, unknown>>(
        `SELECT owner, object_name, object_type, status, last_ddl_time
         FROM all_objects
         WHERE object_name LIKE :pattern
           AND object_name NOT LIKE 'BIN$%'
           AND (:owner IS NULL OR owner = :owner)
           AND (:object_type IS NULL OR object_type = :object_type)
         ORDER BY owner, object_type, object_name`,
        {
          pattern: toLikePattern(args.name),
          owner: args.schema ? normalizeIdentifier(args.schema) : null,
          object_type: args.object_type ? args.object_type.trim().toUpperCase() : null,
        },
        { ...OBJECT_OPTS, maxRows: SEARCH_LIMIT + 1 }
      );
      const rows = result.rows ?? [];
      return jsonResult(conn.name, {
        objects: rows.slice(0, SEARCH_LIMIT),
        truncated: rows.length > SEARCH_LIMIT,
      });
    });
  }));

  server.registerTool("get_ddl", {
    title: "Get DDL / Source",
    description: "Get the DDL of an object via DBMS_METADATA — table definitions, view queries, and full PL/SQL source of procedures, functions, packages, and triggers",
    inputSchema: z.object({
      connection,
      schema: z.string().describe("Schema/owner name"),
      name: z.string().describe("Object name"),
      object_type: z.enum(DDL_OBJECT_TYPES).describe("Object type. PACKAGE returns spec and body together."),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const conn = resolveConnection(args.connection, config.connections);
    const owner = normalizeIdentifier(args.schema);
    const name = normalizeIdentifier(args.name);

    return withConnection(conn.name, async (db) => {
      await db.execute(
        `BEGIN
           DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM, 'SEGMENT_ATTRIBUTES', FALSE);
           DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM, 'SQLTERMINATOR', TRUE);
         END;`
      );
      const result = await db.execute<{ DDL: string }>(
        `SELECT DBMS_METADATA.GET_DDL(:object_type, :name, :owner) AS ddl FROM dual`,
        { object_type: args.object_type, name, owner },
        OBJECT_OPTS
      );
      return {
        content: [{
          type: "text" as const,
          text: `-- connection: ${conn.name}\n${(result.rows?.[0]?.DDL ?? "").trim()}`,
        }],
      };
    });
  }));
}
