/**
 * SQL 关键字清单单测（2026-10-16 裁定「前后端禁止 sql 关键字字段名」）：集合大小与代表词
 * 锚定（PG pg_get_keywords() catcode ∈ {R,T} 全集 101 项，镜像原仓后端 SqlKeywords.RESERVED），
 * 两侧任一漂移即红。§2-6 测试要点矩阵 shared/ 行语义锚点迁移。
 */
import { describe, expect, test } from "vitest";
import { SQL_KEYWORDS, isSqlKeyword } from "./sql-keywords";

describe("SQL 关键字清单（前后端双闸的 FE 侧镜像）", () => {
  test("集合大小 101 且全为小写标识符", () => {
    expect(SQL_KEYWORDS.size).toBe(101);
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
