/**
 * 汇总规则线格式解析单测（§2-6 测试要点矩阵 shared/ 行：fn 大写归一、脏行剔除）。
 */
import { describe, expect, test } from "vitest";
import { parseAggRules } from "./agg-rules";

describe("parseAggRules（线格式解析）", () => {
  test("fn 归一大写；合法行原样保留（source 支持孙表列点分路径）", () => {
    expect(
      parseAggRules({
        aggRules: [
          { fn: "sum", source: "device_no", target: "device_count" },
          { fn: "Avg", source: "qc_records.score", target: "avg_score" },
        ],
      }),
    ).toEqual([
      { fn: "SUM", source: "device_no", target: "device_count" },
      { fn: "AVG", source: "qc_records.score", target: "avg_score" },
    ]);
  });

  test("脏行剔除：空 source / 空 target 条目不入结果；非对象条目跳过", () => {
    expect(
      parseAggRules({
        aggRules: [
          { fn: "SUM", source: "", target: "total" },
          { fn: "SUM", source: "a", target: "" },
          null,
          "junk",
          { fn: "COUNT", source: "a", target: "b" },
        ],
      }),
    ).toEqual([{ fn: "COUNT", source: "a", target: "b" }]);
  });

  test("非数组 / 缺键 / undefined 返回空集", () => {
    expect(parseAggRules(undefined)).toEqual([]);
    expect(parseAggRules({})).toEqual([]);
    expect(parseAggRules({ aggRules: "not-an-array" })).toEqual([]);
  });
});
