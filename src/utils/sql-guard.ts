const READ_ONLY_PREFIXES = ["SELECT", "WITH"];
const WRITE_PREFIXES = ["INSERT", "UPDATE", "DELETE", "MERGE"];
const DDL_PREFIXES = [
  "CREATE",
  "ALTER",
  "DROP",
  "TRUNCATE",
  "RENAME",
  "COMMENT",
  "GRANT",
  "REVOKE",
];

/**
 * Replaces comments with a space and string literal contents with nothing, so keyword
 * checks don't match text inside them. Oracle q'[...]' literals are not handled.
 */
export function stripCommentsAndStrings(sql: string): string {
  return sql.replace(/--[^\n]*|\/\*[\s\S]*?\*\/|'(?:[^']|'')*'/g, (match) =>
    match.startsWith("'") ? "''" : " "
  );
}

function getFirstKeyword(sql: string): string {
  const match = stripCommentsAndStrings(sql).trimStart().match(/^[A-Za-z]+/);
  return match ? match[0].toUpperCase() : "";
}

export function isReadOnlySQL(sql: string): boolean {
  return checkReadOnlySQL(sql) === null;
}

/** Returns null if the statement is an accepted read-only query, otherwise the reason it was rejected. */
export function checkReadOnlySQL(sql: string): string | null {
  if (!READ_ONLY_PREFIXES.includes(getFirstKeyword(sql))) {
    return "Only SELECT/WITH queries are allowed here.";
  }
  const code = stripCommentsAndStrings(sql);
  // WITH FUNCTION/PROCEDURE (12c+) can run PL/SQL, including autonomous transactions that write.
  if (/^\s*WITH\s+(FUNCTION|PROCEDURE)\b/i.test(code)) {
    return "WITH FUNCTION/PROCEDURE blocks are not allowed in read-only queries.";
  }
  if (/\bFOR\s+UPDATE\b/i.test(code)) {
    return "SELECT ... FOR UPDATE locks rows and is not allowed in read-only queries.";
  }
  return null;
}

export function isWriteSQL(sql: string): boolean {
  return WRITE_PREFIXES.includes(getFirstKeyword(sql));
}

export function isDDL(sql: string): boolean {
  return DDL_PREFIXES.includes(getFirstKeyword(sql));
}

export function classifySQL(sql: string): "read" | "write" | "ddl" | "unknown" {
  if (isReadOnlySQL(sql)) return "read";
  if (isWriteSQL(sql)) return "write";
  if (isDDL(sql)) return "ddl";
  return "unknown";
}
