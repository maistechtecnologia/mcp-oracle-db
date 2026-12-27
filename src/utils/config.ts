import { readFileSync } from "node:fs";
import { homedir } from "node:os";

export type ConnectionMode = "readonly" | "readwrite";

export interface ConnectionConfig {
  name: string;
  user: string;
  password: string;
  connectionString: string;
  tnsAdmin?: string;
  walletLocation?: string;
  mode: ConnectionMode;
  description?: string;
}

export interface OracleConfig {
  connections: ConnectionConfig[];
  maxRows: number;
  queryTimeoutMs: number;
}

export type ConfigResult =
  | { ok: true; config: OracleConfig }
  | { ok: false; message: string };

export const DEFAULT_MAX_ROWS = 1000;
export const DEFAULT_QUERY_TIMEOUT_MS = 30_000;

const CONNECTION_NAME_PATTERN = /^[A-Za-z][A-Za-z0-9_-]{0,31}$/;

export const SETUP_INSTRUCTIONS = `
=== mcp-oracle-db: Configuration Required ===

Option 1 — single database (environment variables):

  ORACLE_USER                 Database user (e.g. APP_RO)
  ORACLE_PASSWORD             User password
  ORACLE_CONNECTION_STRING    Connection string (e.g. localhost:1521/XEPDB1)
  ORACLE_TNS_ADMIN            (optional) Path to TNS admin directory (tnsnames.ora)
  ORACLE_WALLET_LOCATION      (optional) Path to Oracle Wallet (Autonomous DB)
  ORACLE_MODE                 (optional) readonly (default) or readwrite

Option 2 — multiple databases (e.g. hml + prod) via a JSON file:

  ORACLE_CONFIG=/path/to/connections.json

  {
    "connections": {
      "hml": {
        "user": "APP",
        "passwordEnv": "ORACLE_HML_PASSWORD",
        "connectionString": "hml-db:1521/APP",
        "mode": "readwrite"
      },
      "prod": {
        "user": "APP_RO",
        "passwordEnv": "ORACLE_PROD_PASSWORD",
        "connectionString": "prod-db:1521/APP",
        "mode": "readonly",
        "description": "Production - read only"
      }
    }
  }

  Passwords are read from the environment variable named in "passwordEnv".

Global options:
  ORACLE_MAX_ROWS             Max rows per query result (default: ${DEFAULT_MAX_ROWS})
  ORACLE_QUERY_TIMEOUT        Per-call timeout in seconds (default: ${DEFAULT_QUERY_TIMEOUT_MS / 1000})

Example MCP client configuration:

{
  "mcpServers": {
    "oracle": {
      "command": "npx",
      "args": ["-y", "mcp-oracle-db"],
      "env": {
        "ORACLE_CONFIG": "/path/to/connections.json",
        "ORACLE_HML_PASSWORD": "...",
        "ORACLE_PROD_PASSWORD": "..."
      }
    }
  }
}
`.trim();

class ConfigError extends Error {}

function parseMode(raw: unknown, where: string): ConnectionMode {
  if (raw === undefined || raw === null || raw === "") return "readonly";
  const mode = String(raw).toLowerCase();
  if (mode !== "readonly" && mode !== "readwrite") {
    throw new ConfigError(`${where}: invalid mode "${raw}" (expected "readonly" or "readwrite")`);
  }
  return mode;
}

function parsePositiveInt(raw: string | undefined, fallback: number, name: string): number {
  if (raw === undefined || raw === "") return fallback;
  const value = Number(raw);
  if (!Number.isInteger(value) || value <= 0) {
    throw new ConfigError(`${name} must be a positive integer (got "${raw}")`);
  }
  return value;
}

function expandHome(path: string): string {
  return path.startsWith("~/") ? homedir() + path.slice(1) : path;
}

function optionalString(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() !== "" ? value : undefined;
}

function parseFileConnection(name: string, raw: unknown, env: NodeJS.ProcessEnv): ConnectionConfig {
  const where = `connection "${name}"`;
  if (!CONNECTION_NAME_PATTERN.test(name)) {
    throw new ConfigError(`${where}: names must start with a letter and contain only letters, digits, "_" or "-" (max 32 chars)`);
  }
  if (typeof raw !== "object" || raw === null) {
    throw new ConfigError(`${where}: must be an object`);
  }
  const c = raw as Record<string, unknown>;

  const user = optionalString(c.user);
  const connectionString = optionalString(c.connectionString) ?? optionalString(c.connectString);
  if (!user) throw new ConfigError(`${where}: "user" is required`);
  if (!connectionString) throw new ConfigError(`${where}: "connectionString" is required`);

  let password: string | undefined;
  const passwordEnv = optionalString(c.passwordEnv);
  if (passwordEnv) {
    password = env[passwordEnv];
    if (!password) throw new ConfigError(`${where}: environment variable ${passwordEnv} (passwordEnv) is not set`);
  } else {
    password = optionalString(c.password);
    if (!password) throw new ConfigError(`${where}: set "passwordEnv" (recommended) or "password"`);
  }

  return {
    name,
    user,
    password,
    connectionString,
    tnsAdmin: optionalString(c.tnsAdmin),
    walletLocation: optionalString(c.walletLocation),
    mode: parseMode(c.mode, where),
    description: optionalString(c.description),
  };
}

function loadFileConnections(path: string, env: NodeJS.ProcessEnv): ConnectionConfig[] {
  let parsed: unknown;
  try {
    parsed = JSON.parse(readFileSync(expandHome(path), "utf8"));
  } catch (error) {
    throw new ConfigError(`Could not read ORACLE_CONFIG file "${path}": ${(error as Error).message}`);
  }
  const connections = (parsed as { connections?: unknown })?.connections;
  if (typeof connections !== "object" || connections === null || Array.isArray(connections)) {
    throw new ConfigError(`ORACLE_CONFIG file "${path}" must contain a "connections" object`);
  }
  return Object.entries(connections).map(([name, raw]) => parseFileConnection(name, raw, env));
}

function loadEnvConnection(env: NodeJS.ProcessEnv): ConnectionConfig | null {
  const user = env.ORACLE_USER;
  const password = env.ORACLE_PASSWORD;
  const connectionString = env.ORACLE_CONNECTION_STRING;
  if (!user && !password && !connectionString) return null;

  const missing = [
    !user && "ORACLE_USER",
    !password && "ORACLE_PASSWORD",
    !connectionString && "ORACLE_CONNECTION_STRING",
  ].filter(Boolean);
  if (missing.length > 0) {
    throw new ConfigError(`Missing environment variables: ${missing.join(", ")}`);
  }

  return {
    name: optionalString(env.ORACLE_CONNECTION_NAME) ?? "default",
    user: user!,
    password: password!,
    connectionString: connectionString!,
    tnsAdmin: optionalString(env.ORACLE_TNS_ADMIN),
    walletLocation: optionalString(env.ORACLE_WALLET_LOCATION),
    mode: parseMode(env.ORACLE_MODE, "ORACLE_MODE"),
  };
}

export function loadConfig(env: NodeJS.ProcessEnv = process.env): ConfigResult {
  try {
    const connections: ConnectionConfig[] = [];
    if (env.ORACLE_CONFIG) connections.push(...loadFileConnections(env.ORACLE_CONFIG, env));

    const envConnection = loadEnvConnection(env);
    if (envConnection) {
      if (connections.some((c) => c.name === envConnection.name)) {
        throw new ConfigError(`Connection "${envConnection.name}" is defined both in ORACLE_CONFIG and in ORACLE_* variables`);
      }
      connections.push(envConnection);
    }

    if (connections.length === 0) {
      return { ok: false, message: `No Oracle connection configured.\n\n${SETUP_INSTRUCTIONS}` };
    }

    return {
      ok: true,
      config: {
        connections,
        maxRows: parsePositiveInt(env.ORACLE_MAX_ROWS, DEFAULT_MAX_ROWS, "ORACLE_MAX_ROWS"),
        queryTimeoutMs: parsePositiveInt(env.ORACLE_QUERY_TIMEOUT, DEFAULT_QUERY_TIMEOUT_MS / 1000, "ORACLE_QUERY_TIMEOUT") * 1000,
      },
    };
  } catch (error) {
    if (error instanceof ConfigError) {
      return { ok: false, message: `${error.message}\n\n${SETUP_INSTRUCTIONS}` };
    }
    throw error;
  }
}
