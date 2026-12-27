import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import configModule from "../dist/utils/config.js";

const { loadConfig } = configModule;

function writeConfig(content) {
  const dir = mkdtempSync(join(tmpdir(), "mcp-oracle-test-"));
  const file = join(dir, "connections.json");
  writeFileSync(file, typeof content === "string" ? content : JSON.stringify(content));
  return file;
}

test("reports unconfigured when nothing is set", () => {
  const result = loadConfig({});
  assert.equal(result.ok, false);
  assert.match(result.message, /No Oracle connection configured/);
});

test("legacy env vars produce a single readonly 'default' connection", () => {
  const result = loadConfig({ ORACLE_USER: "u", ORACLE_PASSWORD: "p", ORACLE_CONNECTION_STRING: "h:1521/s" });
  assert.equal(result.ok, true);
  assert.equal(result.config.connections.length, 1);
  assert.equal(result.config.connections[0].name, "default");
  assert.equal(result.config.connections[0].mode, "readonly");
  assert.equal(result.config.maxRows, 1000);
  assert.equal(result.config.queryTimeoutMs, 30000);
});

test("partial env vars report which are missing", () => {
  const result = loadConfig({ ORACLE_USER: "u" });
  assert.equal(result.ok, false);
  assert.match(result.message, /ORACLE_PASSWORD, ORACLE_CONNECTION_STRING/);
});

test("loads multiple connections from ORACLE_CONFIG with passwords from env", () => {
  const file = writeConfig({
    connections: {
      hml: { user: "APP", passwordEnv: "HML_PWD", connectionString: "hml:1521/APP", mode: "readwrite" },
      prod: { user: "APP_RO", passwordEnv: "PROD_PWD", connectionString: "prod:1521/APP", description: "Production" },
    },
  });
  const result = loadConfig({ ORACLE_CONFIG: file, HML_PWD: "a", PROD_PWD: "b", ORACLE_MAX_ROWS: "50" });
  assert.equal(result.ok, true);
  const [hml, prod] = result.config.connections;
  assert.deepEqual([hml.name, hml.mode, hml.password], ["hml", "readwrite", "a"]);
  assert.deepEqual([prod.name, prod.mode, prod.password, prod.description], ["prod", "readonly", "b", "Production"]);
  assert.equal(result.config.maxRows, 50);
});

test("rejects missing password env, bad mode, bad name and bad numbers", () => {
  const missingPwd = writeConfig({ connections: { hml: { user: "A", passwordEnv: "NOPE", connectionString: "x" } } });
  assert.match(loadConfig({ ORACLE_CONFIG: missingPwd }).message, /NOPE/);

  const badMode = writeConfig({ connections: { hml: { user: "A", password: "p", connectionString: "x", mode: "admin" } } });
  assert.match(loadConfig({ ORACLE_CONFIG: badMode }).message, /invalid mode/);

  const badName = writeConfig({ connections: { "my db": { user: "A", password: "p", connectionString: "x" } } });
  assert.match(loadConfig({ ORACLE_CONFIG: badName }).message, /names must start with a letter/);

  assert.match(loadConfig({ ORACLE_USER: "u", ORACLE_PASSWORD: "p", ORACLE_CONNECTION_STRING: "x", ORACLE_MAX_ROWS: "abc" }).message, /ORACLE_MAX_ROWS/);
  assert.match(loadConfig({ ORACLE_CONFIG: writeConfig("{ not json") }).message, /Could not read ORACLE_CONFIG/);
});

test("rejects a name defined both in the file and in env vars", () => {
  const file = writeConfig({ connections: { default: { user: "A", password: "p", connectionString: "x" } } });
  const result = loadConfig({ ORACLE_CONFIG: file, ORACLE_USER: "u", ORACLE_PASSWORD: "p", ORACLE_CONNECTION_STRING: "y" });
  assert.match(result.message, /defined both/);
});
