// 算子矩阵 + 单元格格式化纯函数测试（§2-6-2 前端侧同口径矩阵 / §2-11-⑪ formatCellBy 词典）。
import { describe, expect, it } from "vitest";
import {
  familyOf,
  opsForDataType,
  requiredArityOf,
  splitTokenList,
  toContractCondition,
  validateDraftCondition,
  type ConditionDraft,
} from "./ops-matrix";
import { formatCell, truncateTemporal } from "./format-cell";
import type { DataSchemaColumn } from "../runtime-client";

const column = (dataType: string, queryable = true): DataSchemaColumn => ({
  columnName: "c1",
  dataType,
  queryable,
});

describe("算子矩阵（familyOf × opsForDataType）", () => {
  it("序关系只给可排序列（数值 / 时间）；文本算子只给文本列", () => {
    expect(opsForDataType("integer")).toContain("BETWEEN");
    expect(opsForDataType("integer")).not.toContain("CONTAINS");
    expect(opsForDataType("string")).toContain("CONTAINS");
    expect(opsForDataType("string")).not.toContain("GT");
    expect(opsForDataType("datetime")).toEqual(["EQ", "NE", "GT", "GE", "LT", "LE", "BETWEEN"]);
    expect(opsForDataType("boolean")).toEqual(["EQ", "NE"]);
  });

  it("HAS_ANY 逗号多值令牌——multi 家族可携；EQ/NE 兜底", () => {
    expect(opsForDataType("enum_multi")).toContain("HAS_ANY");
    expect(opsForDataType("attachment")).toEqual(["EQ", "NE"]);
  });

  it("familyOf 伪类型容错（varchar / timestamp 前缀家族映射）", () => {
    expect(familyOf("varchar(64)")).toBe("text");
    expect(familyOf("timestamp")).toBe("temporal");
    expect(familyOf("money")).toBe("number");
  });
});

describe("值基数与条件校验（validateDraftCondition / arity）", () => {
  it("BETWEEN 恰二、其余恰一、空值拒", () => {
    expect(requiredArityOf("BETWEEN")).toBe(2);
    expect(requiredArityOf("EQ")).toBe(1);
    const draft: ConditionDraft = { field: "c1", op: "BETWEEN", values: ["1", "2"] };
    expect(validateDraftCondition(draft, true, opsForDataType("integer"))).toBeNull();
    expect(
      validateDraftCondition({ ...draft, values: ["1"] }, true, opsForDataType("integer")),
    ).not.toBeNull();
    expect(
      validateDraftCondition(
        { field: "", op: "EQ", values: ["x"] },
        true,
        opsForDataType("string"),
      ),
    ).not.toBeNull();
    expect(
      validateDraftCondition(
        { field: "c1", op: "EQ", values: [""] },
        true,
        opsForDataType("string"),
      ),
    ).not.toBeNull();
  });

  it("算子 × 类型失配 / 仅展示列拒条件", () => {
    expect(
      validateDraftCondition(
        { field: "c1", op: "GT", values: ["1"] },
        true,
        opsForDataType("string"),
      ),
    ).not.toBeNull();
    expect(
      validateDraftCondition(
        { field: "c1", op: "EQ", values: ["1"] },
        false,
        opsForDataType("string"),
      ),
    ).not.toBeNull();
  });

  it("IN / HAS_ANY 逗号拆解进契约", () => {
    expect(splitTokenList("a, b ,c,")).toEqual(["a", "b", "c"]);
    expect(toContractCondition({ field: "tags", op: "IN", values: ["a,b,c"] })).toEqual({
      field: "tags",
      op: "IN",
      values: ["a", "b", "c"],
    });
    expect(toContractCondition({ field: "c1", op: "BETWEEN", values: ["1", "2"] })).toEqual({
      field: "c1",
      op: "BETWEEN",
      values: ["1", "2"],
    });
  });
});

describe("formatCell 词典（布尔本地化 / 时间截断 / 多值拆标签）", () => {
  it("布尔列本地化", () => {
    expect(formatCell(column("boolean"), true, "是", "否")).toEqual({
      tokens: ["是"],
      kind: "text",
    });
    expect(formatCell(column("boolean"), "false", "是", "否")).toEqual({
      tokens: ["否"],
      kind: "text",
    });
  });

  it("时间截断（timestamp → 分钟 / date → 日）", () => {
    expect(truncateTemporal("2026-11-14T08:30:00Z", "temporal")).toBe("2026-11-14 08:30");
    expect(truncateTemporal("2026-11-14", "date")).toBe("2026-11-14");
  });

  it("多值逗号拆解转标签；空值 —", () => {
    expect(formatCell(column("enum_multi"), "a,b", "是", "否")).toEqual({
      tokens: ["a", "b"],
      kind: "labels",
    });
    expect(formatCell(column("string"), null, "是", "否")).toEqual({ tokens: [], kind: "text" });
  });
});
