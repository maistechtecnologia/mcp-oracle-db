# Configure mcp-oracle-db in your AI client

This server uses **local MCP over stdio**. Run it on the same machine as the
client (or its selected execution environment), with database network access.
These samples are not URLs you can paste into web-only clients that require
a remote MCP server. Do not expose a database or its keys to make these examples work.

## 1. Prepare the server and credentials

The desktop samples use **Node.js 22+** and Node's `--env-file` option. From
this repository root:

```sh
npm ci
npm run build
```

1. Copy [database.env.example](examples/database.env.example) to a private
   location **outside** the repository. On macOS/Linux, use `chmod 600` on
   the completed file; on Windows, restrict its file permissions to your user.
2. Replace the placeholders in the environment file and the chosen client
   example. Use absolute paths to Node, the private env file, and the built
   `dist/index.js`. Use `command -v node` (macOS/Linux) or `where.exe node`
   (Windows) to find Node. Escape backslashes in JSON on Windows.
3. Keep the database user/role read-only and start with `readonly`. The
   MCP's mode is not a substitute for database grants.

The current GitHub main branch supports a single Oracle connection. The
published npm version 1.1.0 also supports multiple connections: set
`ORACLE_CONFIG` to a private connections JSON, use `passwordEnv` to reference
environment variables rather than embedding passwords, and pass the intended
connection explicitly to `query`. For Codex, append each `passwordEnv` name to
the `env_vars` allowlist. For TNS or wallets, use absolute paths and make the
network or VPN available on the machine running the client.

For the published 1.1.0 package, replace the launcher with `"command": "npx"` and `"args": ["--yes", "mcp-oracle-db@1.1.0"]` **only** if the client receives the Oracle environment variables. Otherwise keep the local Node launcher.

## 2. Add the server to the client

Merge only the new server entry into existing configuration; do not replace
other servers. Never put real passwords, passphrases or keys in these examples.

| Client | Starter file | Where to add the entry |
|---|---|---|
| [Codex CLI / app / IDE extension](https://developers.openai.com/codex/mcp) | [Local TOML](examples/codex-local.toml) or [npm TOML](examples/codex-npm.toml) | User `~/.codex/config.toml` or trusted project `.codex/config.toml`; use one example, not both. |
| [Claude Code](https://code.claude.com/docs/en/mcp) | [Desktop JSON](examples/desktop-clients.json) | Project-root `.mcp.json`; approve the server when asked. Use a private user-scope configuration if paths should not appear in the project. |
| [Claude Desktop](https://modelcontextprotocol.io/docs/develop/connect-local-servers) | [Desktop JSON](examples/desktop-clients.json) | Settings → Developer → Edit Config. Fully quit and reopen after editing. |
| [Cursor](https://cursor.com/docs/context/mcp) | [Desktop JSON](examples/desktop-clients.json) | Project `.cursor/mcp.json` or user `~/.cursor/mcp.json`. |
| [VS Code / GitHub Copilot](https://code.visualstudio.com/docs/agents/reference/mcp-configuration) | [VS Code JSON](examples/vscode-mcp.json) | Workspace `.vscode/mcp.json` or run **MCP: Open User Configuration**. This client uses `servers`, not `mcpServers`. |
| [Gemini CLI](https://geminicli.com/docs/tools/mcp-server/) | [Gemini JSON](examples/gemini-settings.json) | `~/.gemini/settings.json` or project `.gemini/settings.json`. Leave tool approval enabled. |
| [Windsurf / Cascade](https://docs.windsurf.com/windsurf/cascade/mcp) | [Desktop JSON](examples/desktop-clients.json) | Open MCP settings or merge into `~/.codeium/windsurf/mcp_config.json`. |
| [JetBrains AI Assistant](https://www.jetbrains.com/help/ai-assistant/mcp.html) | [Desktop JSON](examples/desktop-clients.json) | Settings → Tools → AI Assistant → Model Context Protocol (MCP) → Add. Select stdio if the IDE asks. |

For Codex's npm example, `env_vars` forwards names from the environment of
the running Codex process; it does not load your shell profile or private
env file. If a GUI launch does not inherit those variables, use the local
Node template. Set only the variables needed for your authentication mode.

## Multiple Oracle databases on Windows

Use the published `mcp-oracle-db@1.1.0` or a local build that supports
`ORACLE_CONFIG`. The single-connection build from GitHub main (version 1.0.0)
does not support this option.

1. Copy [the two-connection sample](examples/oracle-connections.multiple.json)
   to `C:/Private/oracle-connections.json`, outside the repository and any
   shared folder. Restrict access to your Windows user. Replace the example
   users, passwords and addresses. The names `relatorios` and `operacoes`
   are aliases you can change. Use Oracle accounts with read-only grants.
2. Choose one of the client configurations below. Adjust its
   `ORACLE_CONFIG` path if you saved the file elsewhere. Replace the old
   Oracle entry instead of configuring a second one. Remove
   `ORACLE_USER`, `ORACLE_PASSWORD` and `ORACLE_CONNECTION_STRING` from
   the environment passed to this entry unless you deliberately want an
   additional single-database connection.
3. Reopen the client. Ask it to run `list_connections`, then use `query`
   with `SELECT 1 AS MCP_OK FROM DUAL` for each alias separately. With more
   than one database, the client must supply the `connection` field when
   calling `query`.

| Client | Windows template |
|---|---|
| Codex | [TOML](examples/codex-windows-multiple.toml) for project `.codex/config.toml` or the user config. |
| VS Code / GitHub Copilot | [JSON with `servers`](examples/vscode-windows-multiple.json). |
| Claude Code, Claude Desktop, Cursor, Gemini CLI, Windsurf, JetBrains AI Assistant | [JSON with `mcpServers`](examples/desktop-windows-multiple.json); use the client paths in the setup table above. |

The templates use `cmd.exe` and `npx.cmd`; install Node.js and make sure
`npx.cmd` is on the client's PATH. For a local build, keep the launcher in
the client setup table and put `ORACLE_CONFIG` in the private env file
instead. Point both the app and the launcher at files on the same machine.

**Passwords:** The sample uses `password` because it works without setting
any password environment variables. This stores the password as plaintext.
Do not commit, sync or share the completed file. If you prefer to keep
passwords out of the JSON, replace each `password` field with
`passwordEnv` containing the name of that database's password variable.
Set those variables in the client environment and, for Codex, add their
names to `env_vars`. Use either `password` or `passwordEnv` per database,
not both.

## 3. Verify the connection

- Check that the server is listed: `codex mcp list`, `claude mcp list` or
  `gemini mcp list`, or the client's MCP panel.
- If the only tool available is `oracle_setup`, fix missing configuration
  before testing. If the server does not start, check the absolute paths and
  Node version. If startup works but the query fails, check network access,
  credentials and database grants.
- Use `query` with `SELECT 1 AS MCP_OK FROM DUAL`. Expect one row with
  `MCP_OK = 1`. This test does not read business tables or write data.

Use a separate, deliberately configured database account for any write
workflow. Do not auto-approve write tools in clients that allow it.
