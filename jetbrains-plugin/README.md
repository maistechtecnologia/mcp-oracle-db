# Oracle Chat — JetBrains plugin

Chat with your Oracle databases inside IntelliJ IDEA, DataGrip, and other JetBrains IDEs (2026.2+), powered by Claude and the [`mcp-oracle-db`](../README.md) server.

- **Oracle Chat** tool window: ask in natural language; the assistant explores schemas, runs queries, and answers with tables and SQL
- Several databases in one conversation (e.g. `hml` and `prod`), each `readonly` or `readwrite`
- Every write (`execute` / `ddl`) opens a confirmation dialog with the SQL and target connection — production-looking names are flagged
- **Insert into editor** / **Copy** links under every SQL block
- **Ask Oracle Chat** in the editor context menu sends the selected SQL to the chat
- API key and database passwords stored in the IDE password safe

## Requirements

- JetBrains IDE 2026.2 or newer
- Node.js 18+ on the machine (the plugin starts `npx -y mcp-oracle-db@^1.1.0`)
- An [Anthropic API key](https://console.anthropic.com/) — usage is billed to that key

> Query results are sent to the Claude API as part of the conversation. Make sure that is acceptable for the data in the databases you connect.

## Setup

1. Install the plugin (from disk: `build/distributions/oracle-chat-*.zip`, via **Settings | Plugins | ⚙ | Install Plugin from Disk…**)
2. **Settings | Tools | Oracle Chat**
   - paste the Anthropic API key
   - add connections (name, user, password, `host:port/service`, mode) and use **Test Connection**
3. Open the **Oracle Chat** tool window (right sidebar)

### Settings

| Setting | Default | Notes |
|---|---|---|
| Model | `claude-opus-5-5` | Also `claude-sonnet-5-5` / `claude-haiku-5-5` for lower cost |
| Effort | `medium` | Higher reasons more, costs more |
| Command | `npx -y mcp-oracle-db@^1.1.0` | Use `node /path/to/mcp-oracle-db/dist/index.js` for a local build |
| Max rows per query | `200` | Passed to the server as `ORACLE_MAX_ROWS` |

## How it works

```
Oracle Chat tool window ──► Claude API (streaming, tool use)
        │                        │ tool calls
        ▼                        ▼
  mcp-oracle-db (child process, MCP over stdio) ──► Oracle (hml, prod, …)
```

The plugin writes a temporary `connections.json` (no passwords) and passes passwords to the server process through environment variables. The server is restarted automatically when settings change.

## Development

```bash
# build against an installed IDE instead of downloading one
echo "platformLocalPath=$HOME/Applications/IntelliJ IDEA.app" >> ~/.gradle/gradle.properties

./gradlew runIde        # sandbox IDE with the plugin
./gradlew test          # unit tests (+ integration tests when ORACLE_TEST_* is set)
./gradlew buildPlugin   # build/distributions/oracle-chat-<version>.zip
```

Integration tests run the real server from `../dist` (run `npm run build` in the repository root first):

```bash
docker run -d -p 1521:1521 -e ORACLE_PASSWORD=secret -e APP_USER=APP -e APP_USER_PASSWORD=secret gvenzl/oracle-free:23-slim-faststart
ORACLE_TEST_CONNECTION_STRING=localhost:1521/FREEPDB1 ORACLE_TEST_USER=APP ORACLE_TEST_PASSWORD=secret ./gradlew test
```
