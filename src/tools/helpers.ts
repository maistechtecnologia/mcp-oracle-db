import { z } from "zod";
import { ConnectionConfig } from "../utils/config.js";

type TextContent = { type: "text"; text: string };
export type ToolResult = { content: TextContent[]; isError?: boolean };

export class ToolError extends Error {}

const MAX_BINARY_PREVIEW_BYTES = 64;

function jsonReplacer(_key: string, value: unknown): unknown {
  if (typeof value === "bigint") return value.toString();
  // Buffer.toJSON runs before the replacer sees the value, so match its output shape.
  if (value && typeof value === "object" && (value as { type?: unknown }).type === "Buffer" && Array.isArray((value as { data?: unknown }).data)) {
    const bytes = Buffer.from((value as { data: number[] }).data);
    const preview = bytes.subarray(0, MAX_BINARY_PREVIEW_BYTES).toString("hex");
    return `<binary ${bytes.length} bytes: 0x${preview}${bytes.length > MAX_BINARY_PREVIEW_BYTES ? "..." : ""}>`;
  }
  return value;
}

export function jsonResult(connection: string, payload: Record<string, unknown>): ToolResult {
  return {
    content: [{ type: "text", text: JSON.stringify({ connection, ...payload }, jsonReplacer, 2) }],
  };
}

export function errorResult(message: string): ToolResult {
  return { content: [{ type: "text", text: `Error: ${message}` }], isError: true };
}

const ORA_HINTS: Record<string, string> = {
  "ORA-00942": "The object does not exist or the user lacks privileges on it. V$ views need SELECT_CATALOG_ROLE (or SELECT ANY DICTIONARY).",
  "ORA-01031": "Insufficient privileges for this operation.",
  "ORA-01017": "Invalid username/password for this connection.",
  "ORA-31603": "Object not found, or reading DDL of another schema requires SELECT_CATALOG_ROLE.",
  "NJS-040": "Timed out waiting for a pooled connection.",
  "NJS-123": "The call exceeded ORACLE_QUERY_TIMEOUT and was cancelled.",
};

export function describeError(error: unknown): string {
  const message = error instanceof Error ? error.message : String(error);
  const code = message.match(/^(ORA|NJS|DPI)-\d+/)?.[0];
  const hint = code && ORA_HINTS[code];
  return hint ? `${message}\nHint: ${hint}` : message;
}

/** Wraps a tool handler so database and validation errors become MCP error results instead of protocol errors. */
export function safe<A>(handler: (args: A) => Promise<ToolResult>): (args: A) => Promise<ToolResult> {
  return async (args) => {
    try {
      return await handler(args);
    } catch (error) {
      return errorResult(describeError(error));
    }
  };
}

/**
 * Zod schema for the `connection` argument: optional only when a single connection is configured.
 * Tools limited to some connections pass all of them as `configured`, so none is ever picked implicitly.
 */
export function connectionParam(connections: ConnectionConfig[], configured = connections): z.ZodType<string | undefined> {
  const names = connections.map((c) => c.name) as [string, ...string[]];
  const summary = connections
    .map((c) => `"${c.name}" (${c.mode}${c.description ? `, ${c.description}` : ""})`)
    .join(", ");
  const schema = z.enum(names);
  return configured.length === 1
    ? schema.optional().describe(`Connection to use. Available: ${summary}. Defaults to "${names[0]}".`)
    : schema.describe(`Connection to use (required). Available: ${summary}.`);
}

export function resolveConnection(requested: string | undefined, connections: ConnectionConfig[], configured = connections): ConnectionConfig {
  if (requested === undefined) {
    if (configured.length === 1) return connections[0];
    throw new ToolError(`Multiple connections are configured; specify "connection" as one of: ${connections.map((c) => c.name).join(", ")}`);
  }
  const conn = connections.find((c) => c.name === requested);
  if (!conn) {
    throw new ToolError(`Connection "${requested}" is not available here. Available: ${connections.map((c) => c.name).join(", ")}`);
  }
  return conn;
}

/** Oracle stores unquoted identifiers in upper case; "Quoted" identifiers keep their exact case. */
export function normalizeIdentifier(name: string): string {
  const trimmed = name.trim();
  if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) return trimmed.slice(1, -1);
  return trimmed.toUpperCase();
}

export const bindsParam = z
  .record(z.union([z.string(), z.number(), z.null()]))
  .optional()
  .describe("Bind variables as key-value pairs, referenced as :name in the SQL");
