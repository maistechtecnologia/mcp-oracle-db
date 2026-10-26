import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { z } from "zod";
import oracledb from "oracledb";
import { withConnection } from "../connection.js";
import { OracleConfig } from "../utils/config.js";
import { connectionParam, jsonResult, normalizeIdentifier, resolveConnection, safe } from "./helpers.js";

const OBJECT_OPTS = { outFormat: oracledb.OUT_FORMAT_OBJECT };

interface ObjectRow { OBJECT_TYPE: string; OBJECT_NAME: string; STATUS: string }
interface ColumnRow {
  TABLE_NAME: string;
  COLUMN_NAME: string;
  DATA_TYPE: string;
  DATA_LENGTH: number;
  DATA_PRECISION: number | null;
  DATA_SCALE: number | null;
  NULLABLE: string;
}

interface SchemaSnapshot {
  objects: Map<string, ObjectRow>;
  columns: Map<string, Map<string, string>>;
}

function formatColumn(c: ColumnRow): string {
  let type = c.DATA_TYPE;
  if (c.DATA_PRECISION !== null) {
    type += c.DATA_SCALE ? `(${c.DATA_PRECISION},${c.DATA_SCALE})` : `(${c.DATA_PRECISION})`;
  } else if (/CHAR|RAW/.test(c.DATA_TYPE)) {
    type += `(${c.DATA_LENGTH})`;
  }
  return `${type}${c.NULLABLE === "N" ? " NOT NULL" : ""}`;
}

async function snapshot(connection: string, owner: string): Promise<SchemaSnapshot> {
  return withConnection(connection, async (db) => {
    // System-generated names (SYS_C..., SYS_LOB...) differ between databases by design, so skip them.
    const objects = await db.execute<ObjectRow>(
      `SELECT object_type, object_name, status
       FROM all_objects
       WHERE owner = :owner
         AND generated = 'N'
         AND object_name NOT LIKE 'BIN$%'
         AND object_type NOT IN ('LOB', 'TABLE PARTITION', 'INDEX PARTITION', 'TABLE SUBPARTITION', 'INDEX SUBPARTITION')`,
      { owner },
      { ...OBJECT_OPTS, fetchArraySize: 1000 }
    );
    const columns = await db.execute<ColumnRow>(
      `SELECT c.table_name, c.column_name, c.data_type, c.data_length, c.data_precision, c.data_scale, c.nullable
       FROM all_tab_columns c
       JOIN all_tables t ON t.owner = c.owner AND t.table_name = c.table_name
       WHERE c.owner = :owner`,
      { owner },
      { ...OBJECT_OPTS, fetchArraySize: 1000 }
    );

    const snap: SchemaSnapshot = { objects: new Map(), columns: new Map() };
    for (const o of objects.rows ?? []) snap.objects.set(`${o.OBJECT_TYPE} ${o.OBJECT_NAME}`, o);
    for (const c of columns.rows ?? []) {
      if (!snap.columns.has(c.TABLE_NAME)) snap.columns.set(c.TABLE_NAME, new Map());
      snap.columns.get(c.TABLE_NAME)!.set(c.COLUMN_NAME, formatColumn(c));
    }
    return snap;
  });
}

function diffKeys<T>(a: Map<string, T>, b: Map<string, T>): string[] {
  return [...a.keys()].filter((k) => !b.has(k)).sort();
}

export function registerCompareTools(server: McpServer, config: OracleConfig): void {
  const connection = connectionParam(config.connections);

  server.registerTool("compare_schemas", {
    title: "Compare Schemas",
    description:
      "Compare a schema between two connections (e.g. hml vs prod) or two schemas in the same database: objects missing on either side, column differences in common tables, and objects that are INVALID on only one side.",
    inputSchema: z.object({
      source_connection: connection,
      target_connection: connection,
      schema: z.string().describe("Schema/owner on the source side"),
      target_schema: z.string().optional().describe("Schema/owner on the target side (defaults to the same as 'schema')"),
    }),
    annotations: { readOnlyHint: true, openWorldHint: true },
  }, safe(async (args) => {
    const source = resolveConnection(args.source_connection, config.connections);
    const target = resolveConnection(args.target_connection, config.connections);
    const sourceOwner = normalizeIdentifier(args.schema);
    const targetOwner = normalizeIdentifier(args.target_schema ?? args.schema);

    const [a, b] = await Promise.all([snapshot(source.name, sourceOwner), snapshot(target.name, targetOwner)]);

    const tableDifferences = [];
    for (const [table, aCols] of a.columns) {
      const bCols = b.columns.get(table);
      if (!bCols) continue;
      const changed = [...aCols]
        .filter(([col, def]) => bCols.has(col) && bCols.get(col) !== def)
        .map(([col, def]) => ({ column: col, source: def, target: bCols.get(col) }));
      const onlyInSource = diffKeys(aCols, bCols);
      const onlyInTarget = diffKeys(bCols, aCols);
      if (changed.length || onlyInSource.length || onlyInTarget.length) {
        tableDifferences.push({ table, columnsOnlyInSource: onlyInSource, columnsOnlyInTarget: onlyInTarget, changedColumns: changed });
      }
    }

    const statusDifferences = [...a.objects]
      .filter(([key, o]) => b.objects.has(key) && b.objects.get(key)!.STATUS !== o.STATUS)
      .map(([key, o]) => ({ object: key, source: o.STATUS, target: b.objects.get(key)!.STATUS }));

    const warnings = [
      a.objects.size === 0 && `No objects visible in ${source.name}:${sourceOwner} (schema missing or no privileges).`,
      b.objects.size === 0 && `No objects visible in ${target.name}:${targetOwner} (schema missing or no privileges).`,
    ].filter(Boolean);

    return jsonResult(`${source.name} -> ${target.name}`, {
      ...(warnings.length ? { warnings } : {}),
      source: `${source.name}:${sourceOwner}`,
      target: `${target.name}:${targetOwner}`,
      objectCounts: { source: a.objects.size, target: b.objects.size },
      objectsOnlyInSource: diffKeys(a.objects, b.objects),
      objectsOnlyInTarget: diffKeys(b.objects, a.objects),
      tableDifferences: tableDifferences.sort((x, y) => x.table.localeCompare(y.table)),
      statusDifferences,
    });
  }));
}
