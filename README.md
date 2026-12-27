# mcp-oracle-db

An [MCP](https://modelcontextprotocol.io) (Model Context Protocol) server for **Oracle Database**.

Lets AI assistants explore your database schema, run queries, write data, compare environments, and monitor sessions — all through natural language.

Works with Codex, Claude Code, Claude Desktop, Cursor, VS Code/Copilot, Gemini CLI, Windsurf, and JetBrains AI Assistant.

## Features

- **Multiple databases in one session** — e.g. `hml` and `prod` side by side, each with its own mode
- **Explore** — schemas, tables, columns, comments, keys, indexes, object search, DDL and PL/SQL source
- **Query** — SELECT with bind variables, row limits with truncation flag, per-call timeout
- **Compare** — diff a schema between two environments (missing objects, column changes, invalid objects)
- **Write** — INSERT, UPDATE, DELETE, MERGE, DDL (opt-in per connection)
- **Monitor** — explain plans, session info, active sessions, locks
- **Safe** — read-only by default; write tools only exist for connections marked `readwrite`
- **Zero install** — Oracle Thin mode, no Oracle Client needed

## Quick Start

```bash
npx --yes mcp-oracle-db@1.1.1
```

## Configuration

### Single database (environment variables)

| Variable | Required | Default | Description |
|---|---|---|---|
| `ORACLE_USER` | Yes | — | Database username |
| `ORACLE_PASSWORD` | Yes | — | Database password |
| `ORACLE_CONNECTION_STRING` | Yes | — | `host:port/service` or TNS alias |
| `ORACLE_MODE` | No | `readonly` | `readonly` or `readwrite` |
| `ORACLE_CONNECTION_NAME` | No | `default` | Name shown to the assistant |
| `ORACLE_TNS_ADMIN` | No | — | Path to `tnsnames.ora` directory |
| `ORACLE_WALLET_LOCATION` | No | — | Path to Oracle Wallet (for cloud DBs) |

### Multiple databases (`ORACLE_CONFIG`)

Point `ORACLE_CONFIG` to a JSON file (see [`connections.example.json`](connections.example.json)):

```json
{
  "connections": {
    "hml": {
      "user": "APP",
      "passwordEnv": "ORACLE_HML_PASSWORD",
      "connectionString": "hml-db:1521/APP",
      "mode": "readwrite",
      "description": "Homologation"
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
```

| Field | Required | Description |
|---|---|---|
| `user` | Yes | Database username |
| `passwordEnv` | Yes* | Name of the environment variable holding the password (recommended) |
| `password` | Yes* | Plain-text password (avoid; use `passwordEnv`) |
| `connectionString` | Yes | `host:port/service` or TNS alias |
| `mode` | No | `readonly` (default) or `readwrite` |
| `description` | No | Shown to the assistant to tell environments apart |
| `tnsAdmin`, `walletLocation` | No | Same as the env var equivalents |

\* One of `passwordEnv` or `password`.

When more than one connection is configured, every tool requires a `connection` argument — the assistant never picks a database implicitly. `execute` and `ddl` only accept connections with `mode: "readwrite"`, and are not registered at all if there are none.

The env-var connection and `ORACLE_CONFIG` can be combined.

### Global options

| Variable | Default | Description |
|---|---|---|
| `ORACLE_MAX_ROWS` | `1000` | Max rows per query (results report `"truncated": true` when cut) |
| `ORACLE_QUERY_TIMEOUT` | `30` | Per-call timeout in seconds |

### Connection string formats

```bash
# Standard
ORACLE_CONNECTION_STRING=myhost:1521/myservice

# TNS alias
ORACLE_CONNECTION_STRING=MY_TNS_ALIAS
ORACLE_TNS_ADMIN=/path/to/tns_admin

# Oracle Cloud / Autonomous DB (wallet)
ORACLE_CONNECTION_STRING=myatp_high
ORACLE_TNS_ADMIN=/path/to/wallet
ORACLE_WALLET_LOCATION=/path/to/wallet
```

## Setup

### Claude Code

```bash
claude mcp add oracle \
  -e ORACLE_CONFIG=$HOME/.mcp-oracle/connections.json \
  -e ORACLE_HML_PASSWORD=... \
  -e ORACLE_PROD_PASSWORD=... \
  -- npx -y mcp-oracle-db
```

Or share it with your team in a project `.mcp.json` (keep passwords out of the repo — Claude Code expands `${VAR}` from your environment):

```json
{
  "mcpServers": {
    "oracle": {
      "command": "npx",
      "args": ["-y", "mcp-oracle-db"],
      "env": {
        "ORACLE_CONFIG": "${HOME}/.mcp-oracle/connections.json",
        "ORACLE_HML_PASSWORD": "${ORACLE_HML_PASSWORD}",
        "ORACLE_PROD_PASSWORD": "${ORACLE_PROD_PASSWORD}"
      }
    }
  }
}
```

### Claude Desktop

Add to `claude_desktop_config.json`:

```json
{
  "mcpServers": {
    "oracle": {
      "command": "npx",
      "args": ["-y", "mcp-oracle-db"],
      "env": {
        "ORACLE_USER": "your_user",
        "ORACLE_PASSWORD": "your_password",
        "ORACLE_CONNECTION_STRING": "your_host:1521/your_service"
      }
    }
  }
}
```

### Cursor / Windsurf / JetBrains AI Assistant

Same `command` / `args` / `env` as above, in each client's MCP settings.

### Other clients

Copyable, secret-free examples live in [`docs/examples/`](docs/examples):

- Codex: [npm](docs/examples/codex-npm.toml), [local build](docs/examples/codex-local.toml), [two databases on Windows](docs/examples/codex-windows-multiple.toml)
- VS Code / Copilot: [single database](docs/examples/vscode-mcp.json), [two databases on Windows](docs/examples/vscode-windows-multiple.json)
- Gemini CLI: [settings](docs/examples/gemini-settings.json)
- Desktop clients: [single database](docs/examples/desktop-clients.json), [two databases on Windows](docs/examples/desktop-windows-multiple.json)

Start with a read-only database account.

## Tools

### Exploration

| Tool | Description |
|---|---|
| `list_connections` | Configured connections and their modes |
| `list_schemas` | All accessible schemas |
| `list_tables` | Tables, views, materialized views with row estimates and comments |
| `describe_table` | Columns (with comments), primary key, foreign keys, indexes |
| `search_objects` | Find objects by name across schemas |
| `get_ddl` | DDL of tables/views/indexes and full source of procedures, functions, packages, triggers |

### Query

| Tool | Description |
|---|---|
| `query` | Run SELECT/WITH queries (supports bind variables) |

### Compare

| Tool | Description |
|---|---|
| `compare_schemas` | Diff a schema between two connections (or two schemas): missing objects, column differences, INVALID status mismatches |

### Write *(only for `readwrite` connections)*

| Tool | Description |
|---|---|
| `execute` | Run DML — INSERT, UPDATE, DELETE, MERGE (auto-commit) |
| `ddl` | Run DDL — CREATE, ALTER, DROP, TRUNCATE, RENAME, COMMENT, GRANT, REVOKE |

### DBA / Monitoring

| Tool | Description |
|---|---|
| `explain_plan` | Execution plan for a SELECT or DML statement (not executed) |
| `session_info` | Session user, schema, database, container, version |
| `active_sessions` | Active user sessions (needs `SELECT_CATALOG_ROLE`) |
| `locks` | Active locks and blockers (needs `SELECT_CATALOG_ROLE`) |

## Security

- **Use a read-only database user for read-only connections.** The SQL checks below stop accidents, not a determined attacker; database privileges are the real boundary — especially for production.
- **Read-only by default** — a connection can only write when explicitly set to `readwrite`
- **SQL validation** — `query` only accepts SELECT/WITH and rejects `FOR UPDATE` and `WITH FUNCTION/PROCEDURE`
- **Timeouts** — every database call is cancelled after `ORACLE_QUERY_TIMEOUT`
- **Bind variables** — values are passed separately from SQL
- **No credentials in config files** — use `passwordEnv`

## JetBrains plugin

[`jetbrains-plugin/`](jetbrains-plugin/README.md) contains **Oracle Chat**, a plugin for IntelliJ IDEA, DataGrip and other JetBrains IDEs: a chat tool window backed by Claude that uses this server to query your databases, with write confirmation and one-click SQL insertion into the editor.

## Development

```bash
npm install
npm test        # builds and runs unit tests
npm run dev     # tsc --watch
```

## Requirements

- Node.js >= 18
- Oracle Database (any version supported by node-oracledb Thin mode)
- No Oracle Client installation needed

## License

MIT
