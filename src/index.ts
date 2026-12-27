#!/usr/bin/env node

import { readFileSync } from "node:fs";
import { join } from "node:path";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { OracleConfig, loadConfig } from "./utils/config.js";
import { initConnections, closeAllPools } from "./connection.js";
import { registerExplorationTools } from "./tools/exploration.js";
import { registerQueryTools } from "./tools/query.js";
import { registerWriteTools } from "./tools/write.js";
import { registerDBATools } from "./tools/dba.js";
import { registerCompareTools } from "./tools/compare.js";
import { registerUnconfiguredTool } from "./tools/unconfigured.js";

const { version } = JSON.parse(readFileSync(join(__dirname, "..", "package.json"), "utf8")) as { version: string };

function buildInstructions(config: OracleConfig): string {
  const lines = config.connections.map(
    (c) => `- ${c.name}: ${c.mode}${c.description ? ` — ${c.description}` : ""}`
  );
  return [
    "Oracle Database MCP server. Configured connections:",
    ...lines,
    config.connections.length > 1
      ? "Several connections are configured: always pass the 'connection' argument and state which database each result came from. Never assume a write meant for one environment applies to another."
      : "",
    "Explore with list_schemas / list_tables / describe_table / search_objects before writing queries. Prefer bind variables over inlining values.",
  ].filter(Boolean).join("\n");
}

async function main() {
  const result = loadConfig();

  const server = new McpServer(
    { name: "mcp-oracle-db", version },
    {
      instructions: result.ok
        ? buildInstructions(result.config)
        : "Oracle MCP server - NOT CONFIGURED. Call the oracle_setup tool to see setup instructions.",
    }
  );

  if (!result.ok) {
    console.error(`mcp-oracle-db: not configured: ${result.message.split("\n")[0]}`);
    registerUnconfiguredTool(server, result.message);
  } else {
    // Pools are created lazily on first use, so an unreachable database doesn't stop the server from starting.
    initConnections(result.config);
    registerExplorationTools(server, result.config);
    registerQueryTools(server, result.config);
    registerWriteTools(server, result.config);
    registerDBATools(server, result.config);
    registerCompareTools(server, result.config);
    console.error(`mcp-oracle-db ${version} running on stdio (connections: ${result.config.connections.map((c) => `${c.name}/${c.mode}`).join(", ")})`);
  }

  const transport = new StdioServerTransport();
  await server.connect(transport);

  const shutdown = async () => {
    await closeAllPools();
    process.exit(0);
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
  process.stdin.on("close", shutdown);
}

main().catch((error) => {
  console.error("Fatal error:", error);
  process.exit(1);
});
