/**
 * SQL 关键字清单单测（2026-10-16 裁定「前后端禁止 sql 关键字字段名」；2026-11-15 审查重写）：
 * PG pg_get_keywords() catcode ∈ {R,T} 全集 101 项，镜像后端 SqlKeywords.RESERVED。
 * 原断言只查 `size === 101`——删掉一个真关键字、补一个无关词照样绿。现在钉死完整黄金词表
 * （内容锚：增/删/改名任何一项都会红），再叠加命中/放行行为断言。
 */
import { describe, expect, test } from "vitest";
import { SQL_KEYWORDS, isSqlKeyword } from "./sql-keywords";

/** 离线冻结的 101 项黄金词表；与后端清单同步改动时须同时更新本表并说明理由 */
const GOLDEN_KEYWORDS: readonly string[] = [
  "all",
  "analyse",
  "analyze",
  "and",
  "any",
  "array",
  "as",
  "asc",
  "asymmetric",
  "both",
  "case",
  "cast",
  "check",
  "collate",
  "column",
  "constraint",
  "create",
  "current_catalog",
  "current_date",
  "current_role",
  "current_time",
  "current_timestamp",
  "current_user",
  "default",
  "deferrable",
  "desc",
  "distinct",
  "do",
  "else",
  "end",
  "except",
  "false",
  "fetch",
  "for",
  "foreign",
  "from",
  "grant",
  "group",
  "having",
  "in",
  "initially",
  "intersect",
  "into",
  "lateral",
  "leading",
  "limit",
  "localtime",
  "localtimestamp",
  "not",
  "null",
  "offset",
  "on",
  "only",
  "or",
  "order",
  "placing",
  "primary",
  "references",
  "returning",
  "select",
  "session_user",
  "some",
  "symmetric",
  "system_user",
  "table",
  "then",
  "to",
  "trailing",
  "true",
  "union",
  "unique",
  "user",
  "using",
  "variadic",
  "when",
  "where",
  "window",
  "with",
  "authorization",
  "binary",
  "collation",
  "concurrently",
  "cross",
  "current_schema",
  "freeze",
  "full",
  "ilike",
  "inner",
  "is",
  "isnull",
  "join",
  "left",
  "like",
  "natural",
  "notnull",
  "outer",
  "overlaps",
  "right",
  "similar",
  "tablesample",
  "verbose",
];

describe("SQL 关键字清单（前后端双闸的 FE 侧镜像）", () => {
  test("黄金词表逐字比对（101 项内容锚）", () => {
    expect(GOLDEN_KEYWORDS).toHaveLength(101);
    expect(new Set(GOLDEN_KEYWORDS).size).toBe(101);
    expect([...SQL_KEYWORDS].sort()).toEqual([...GOLDEN_KEYWORDS].sort());
  });

  test("集合元素全为小写标识符", () => {
    for (const word of SQL_KEYWORDS) expect(word).toMatch(/^[a-z_]+$/);
  });

  test("保留字命中（实弹 desc）+ 非保留字放行（name/status/value 可作列名）", () => {
    expect(isSqlKeyword("desc")).toBe(true);
    expect(isSqlKeyword("order")).toBe(true);
    expect(isSqlKeyword("select")).toBe(true);
    expect(isSqlKeyword("table")).toBe(true);
    expect(isSqlKeyword("left")).toBe(true);
    expect(isSqlKeyword(" DESC ")).toBe(true);
    expect(isSqlKeyword("name")).toBe(false);
    expect(isSqlKeyword("status")).toBe(false);
    expect(isSqlKeyword("value")).toBe(false);
    expect(isSqlKeyword("description")).toBe(false);
    expect(isSqlKeyword("")).toBe(false);
  });
});
