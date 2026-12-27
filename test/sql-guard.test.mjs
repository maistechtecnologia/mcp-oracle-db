import { test } from "node:test";
import assert from "node:assert/strict";
import guard from "../dist/utils/sql-guard.js";

const { checkReadOnlySQL, isReadOnlySQL, isWriteSQL, isDDL, classifySQL } = guard;

test("accepts plain SELECT and WITH queries", () => {
  assert.equal(checkReadOnlySQL("SELECT * FROM dual"), null);
  assert.equal(checkReadOnlySQL("  with t as (select 1 x from dual) select * from t"), null);
});

test("ignores leading comments when finding the first keyword", () => {
  assert.ok(isReadOnlySQL("-- list users\nSELECT * FROM all_users"));
  assert.ok(isReadOnlySQL("/* hint */ SELECT 1 FROM dual"));
  assert.ok(!isReadOnlySQL("/* SELECT */ DELETE FROM t"));
});

test("rejects writes disguised as queries", () => {
  assert.ok(!isReadOnlySQL("DELETE FROM t"));
  assert.ok(!isReadOnlySQL("EXPLAIN PLAN FOR SELECT 1 FROM dual"));
  assert.match(checkReadOnlySQL("WITH FUNCTION f RETURN NUMBER IS BEGIN RETURN 1; END; SELECT f FROM dual"), /WITH FUNCTION/);
  assert.match(checkReadOnlySQL("SELECT * FROM t WHERE id = 1 FOR UPDATE"), /FOR UPDATE/);
  assert.match(checkReadOnlySQL("select * from t for\n  update nowait"), /FOR UPDATE/);
});

test("does not match keywords inside strings or comments", () => {
  assert.equal(checkReadOnlySQL("SELECT 'for update' AS txt FROM dual"), null);
  assert.equal(checkReadOnlySQL("SELECT 1 FROM dual -- for update"), null);
  assert.equal(checkReadOnlySQL("SELECT 'it''s for update' FROM dual"), null);
});

test("classifies DML and DDL", () => {
  assert.ok(isWriteSQL("insert into t values (1)"));
  assert.ok(isWriteSQL("-- fix\nMERGE INTO t USING s ON (1=1) WHEN MATCHED THEN UPDATE SET x = 1"));
  assert.ok(isDDL("CREATE TABLE t (id NUMBER)"));
  assert.ok(!isDDL("SELECT 1 FROM dual"));
  assert.equal(classifySQL("BEGIN NULL; END;"), "unknown");
});
