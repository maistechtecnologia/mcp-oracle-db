import oracledb from "oracledb";
import { ConnectionConfig, OracleConfig } from "./utils/config.js";

// Return LOBs as plain values instead of Lob streams (which don't serialize to JSON),
// and high-precision NUMBERs as strings so they don't lose precision as JS numbers.
oracledb.fetchTypeHandler = (metadata) => {
  switch (metadata.dbType) {
    case oracledb.DB_TYPE_CLOB:
    case oracledb.DB_TYPE_NCLOB:
      return { type: oracledb.STRING };
    case oracledb.DB_TYPE_BLOB:
      return { type: oracledb.BUFFER };
    case oracledb.DB_TYPE_NUMBER:
      if ((metadata.precision ?? 0) > 15) return { type: oracledb.STRING };
      return undefined;
    default:
      return undefined;
  }
};

const pools = new Map<string, Promise<oracledb.Pool>>();
let currentConfig: OracleConfig | null = null;

export function initConnections(config: OracleConfig): void {
  currentConfig = config;
}

export function getConnectionConfig(name: string): ConnectionConfig {
  const conn = currentConfig?.connections.find((c) => c.name === name);
  if (!conn) throw new Error(`Unknown connection "${name}"`);
  return conn;
}

function createPool(conn: ConnectionConfig): Promise<oracledb.Pool> {
  const attrs: oracledb.PoolAttributes & { configDir?: string; walletLocation?: string } = {
    user: conn.user,
    password: conn.password,
    connectString: conn.connectionString,
    poolMin: 0,
    poolMax: 4,
    poolIncrement: 1,
    poolAlias: conn.name,
  };
  if (conn.tnsAdmin) attrs.configDir = conn.tnsAdmin;
  if (conn.walletLocation) attrs.walletLocation = conn.walletLocation;
  return oracledb.createPool(attrs);
}

async function getPool(name: string): Promise<oracledb.Pool> {
  let pool = pools.get(name);
  if (!pool) {
    const conn = getConnectionConfig(name);
    pool = createPool(conn);
    pools.set(name, pool);
    // Drop failed pools so the next call retries (e.g. the DB was temporarily down).
    pool.then(
      () => console.error(`mcp-oracle-db: pool "${name}" created (mode: ${conn.mode})`),
      () => pools.delete(name)
    );
  }
  return pool;
}

export async function withConnection<T>(
  name: string,
  fn: (conn: oracledb.Connection) => Promise<T>
): Promise<T> {
  const conn = await (await getPool(name)).getConnection();
  if (currentConfig) conn.callTimeout = currentConfig.queryTimeoutMs;
  try {
    return await fn(conn);
  } finally {
    // Releasing to the pool rolls back anything left uncommitted.
    await conn.close();
  }
}

export async function closeAllPools(): Promise<void> {
  const entries = [...pools.values()];
  pools.clear();
  await Promise.allSettled(entries.map(async (p) => (await p).close(0)));
}
