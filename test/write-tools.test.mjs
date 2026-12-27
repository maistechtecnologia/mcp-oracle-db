import { test } from "node:test";
import assert from "node:assert/strict";
import writeModule from "../dist/tools/write.js";

const { registerWriteTools } = writeModule;

const hml = { name: "hml", mode: "readwrite" };
const prod = { name: "prod", mode: "readonly" };

function writeTools(connections) {
  const tools = {};
  registerWriteTools({ registerTool: (name, definition, handler) => { tools[name] = { ...definition, handler }; } }, { connections });
  return tools;
}

test("write tools require a connection when several are configured, even if only one is readwrite", async () => {
  const tools = writeTools([hml, prod]);
  for (const name of ["execute", "ddl"]) {
    const { inputSchema, handler } = tools[name];
    assert.equal(inputSchema.safeParse({ sql: "x" }).success, false);
    assert.equal(inputSchema.safeParse({ connection: "hml", sql: "x" }).success, true);
    assert.equal(inputSchema.safeParse({ connection: "prod", sql: "x" }).success, false);

    const result = await handler({ sql: "x" });
    assert.equal(result.isError, true);
    assert.match(result.content[0].text, /specify "connection" as one of: hml$/);
  }
});

test("write tools keep connection optional when only one is configured", async () => {
  const tools = writeTools([hml]);
  for (const name of ["execute", "ddl"]) {
    assert.equal(tools[name].inputSchema.safeParse({ sql: "x" }).success, true);
    // Reaching the statement check proves the connection was resolved without touching a database.
    assert.match((await tools[name].handler({ sql: "SELECT 1 FROM dual" })).content[0].text, /^Error: Only /);
  }
});
