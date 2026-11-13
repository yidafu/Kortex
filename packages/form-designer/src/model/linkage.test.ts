/**
 * 联动规则 parse/serialize 测试（U10 critical-10：条件值按 dataType 类型化——布尔保持布尔、
 * 数值家族数值、集合类操作符逗号/顿号分隔数组；wire 回读（parseCondition）反序列化为草稿串。
 * 语义对照原仓 property-linkage-rule.test 10 用例 + §2-6 矩阵 linkage 行全锚点）。
 */
import { describe, expect, test } from "vitest";
import type { DataType } from "@kortex/form-runtime";
import {
  coerceScalar,
  conditionValueOf,
  draftToRule,
  operatorsFor,
  parseCondition,
  ruleSummary,
} from "./linkage";
import type { FieldCandidate } from "./linkage";

const CANDIDATES: FieldCandidate[] = [
  { path: "locked", dataType: "boolean" },
  { path: "count", dataType: "integer" },
  { path: "amount", dataType: "money" },
  { path: "tags", dataType: "enum_multi" },
  { path: "reason", dataType: "string" },
];

/** 行集候选（子表列路径，作条件源携量词出线） */
const ROW_SET_CANDIDATES: FieldCandidate[] = [
  ...CANDIDATES,
  { path: "items", dataType: "subtable", rowSet: false },
  { path: "items.stage", dataType: "string", rowSet: true },
  { path: "items.qty", dataType: "integer", rowSet: true },
];

describe("条件值类型化序列化（draftToRule / conditionValueOf）", () => {
  test("布尔：'false'/'0' → false（不再 Boolean('false')===true 反转）", () => {
    const rule = draftToRule(
      "self",
      { effect: "HIDE", conjunction: "AND", rows: [{ field: "locked", op: "EQ", value: "false" }] },
      CANDIDATES,
    );
    expect((rule.condition as Record<string, unknown>).conditions).toEqual([
      { kind: "condition", field: "locked", op: "EQ", value: false },
    ]);
    expect(conditionValueOf("boolean", "EQ", "true")).toBe(true);
    expect(conditionValueOf("boolean", "EQ", "0")).toBe(false);
    // 不可解析为布尔的输入按字符串透传（服务端权威）
    expect(conditionValueOf("boolean", "EQ", "maybe")).toBe("maybe");
  });

  test("数值：integer/money → number；不可解析按字符串透传", () => {
    expect(conditionValueOf("integer", "GT", "10")).toBe(10);
    expect(conditionValueOf("money", "EQ", "99.5")).toBe(99.5);
    expect(conditionValueOf("integer", "GT", "abc")).toBe("abc");
  });

  test("集合类操作符：IN/NOT_IN/HAS_* 逗号/顿号/全角逗号分隔数组（不收布尔）", () => {
    expect(conditionValueOf("enum_multi", "HAS_ANY", "A、B")).toEqual(["A", "B"]);
    expect(conditionValueOf("string", "IN", "A,B")).toEqual(["A", "B"]);
    expect(conditionValueOf("enum_multi", "NOT_HAS", "，C , D")).toEqual(["C", "D"]);
    expect(conditionValueOf("string", "IN", "  ")).toBeUndefined();
    expect(conditionValueOf("boolean", "IN", "true,false")).toEqual([]);
  });

  test("字符串/日期：原样字符串；空串 = 无值（EMPTY/NOT_EMPTY 语义）", () => {
    expect(conditionValueOf("string", "EQ", "设备故障")).toBe("设备故障");
    expect(conditionValueOf("date", "GTE", "2026-03-05")).toBe("2026-03-05");
    expect(conditionValueOf("string", "EMPTY", "")).toBeUndefined();
    expect(coerceScalar(undefined, "x")).toBe("x");
  });

  test("parseCondition 回读：布尔/数组/数值 → 草稿串（可再编辑不丢类型）", () => {
    const node = {
      kind: "group",
      conjunction: "AND",
      conditions: [
        { kind: "condition", field: "locked", op: "EQ", value: false },
        { kind: "condition", field: "tags", op: "HAS_ANY", value: ["A", "B"] },
        { kind: "condition", field: "count", op: "GT", value: 10 },
      ],
    };
    expect(parseCondition(node)).toEqual({
      effect: "HIDE",
      conjunction: "AND",
      rows: [
        { field: "locked", op: "EQ", value: "false" },
        { field: "tags", op: "HAS_ANY", value: "A,B" },
        { field: "count", op: "GT", value: "10" },
      ],
    });
  });

  test("类型化往返：draftToRule → parseCondition 幂等", () => {
    const wire = draftToRule(
      "self",
      { effect: "SHOW", conjunction: "OR", rows: [{ field: "locked", op: "EQ", value: "false" }] },
      CANDIDATES,
    );
    const draft = parseCondition((wire as Record<string, unknown>).condition);
    expect(draft).toEqual({
      effect: "HIDE",
      conjunction: "OR",
      rows: [{ field: "locked", op: "EQ", value: "false" }],
    });
  });
});

describe("只读保留（非本编辑器形态 → parseCondition null）", () => {
  test("嵌套组 / 非法形态 / 缺字段行 返回 null", () => {
    expect(
      parseCondition({
        kind: "group",
        conjunction: "AND",
        conditions: [
          { kind: "condition", field: "a", op: "EQ", value: 1 },
          { kind: "group", conjunction: "OR", conditions: [] },
        ],
      }),
    ).toBeNull();
    expect(parseCondition({ kind: "condition", field: "a", op: "EQ", value: 1 })).toBeNull();
    expect(parseCondition("junk")).toBeNull();
    expect(parseCondition(null)).toBeNull();
    expect(
      parseCondition({
        kind: "group",
        conjunction: "AND",
        conditions: [{ kind: "condition", field: "", op: "EQ", value: 1 }],
      }),
    ).toBeNull();
  });
});

describe("行集量词序列化（子表列条件源）", () => {
  test("行集候选出线携量词：缺省显式落 some、显式 none/every 透传", () => {
    const wire = draftToRule(
      "self",
      {
        effect: "HIDE",
        conjunction: "AND",
        rows: [
          { field: "items.stage", op: "EQ", value: "换件" },
          { field: "items.qty", op: "GT", value: "10", quantifier: "none" },
          { field: "items.stage", op: "NOT_EMPTY", value: "", quantifier: "every" },
        ],
      },
      ROW_SET_CANDIDATES,
    );
    expect((wire.condition as Record<string, unknown>).conditions).toEqual([
      { kind: "condition", field: "items.stage", op: "EQ", value: "换件", quantifier: "some" },
      { kind: "condition", field: "items.qty", op: "GT", value: 10, quantifier: "none" },
      { kind: "condition", field: "items.stage", op: "NOT_EMPTY", quantifier: "every" },
    ]);
  });

  test("非行集候选不出线量词键（主表字段 wire 形态不变）", () => {
    const wire = draftToRule(
      "self",
      { effect: "HIDE", conjunction: "AND", rows: [{ field: "locked", op: "EQ", value: "true" }] },
      ROW_SET_CANDIDATES,
    );
    expect((wire.condition as Record<string, unknown>).conditions).toEqual([
      { kind: "condition", field: "locked", op: "EQ", value: true },
    ]);
  });

  test("parseCondition 回读量词；缺省不造键（历史规则草稿无量词仍可编辑）", () => {
    const draft = parseCondition({
      kind: "group",
      conjunction: "AND",
      conditions: [
        { kind: "condition", field: "items.stage", op: "EQ", value: "换件", quantifier: "none" },
        { kind: "condition", field: "items.qty", op: "GT", value: 3 },
      ],
    });
    expect(draft).toEqual({
      effect: "HIDE",
      conjunction: "AND",
      rows: [
        { field: "items.stage", op: "EQ", value: "换件", quantifier: "none" },
        { field: "items.qty", op: "GT", value: "3" },
      ],
    });
  });

  test("存量点分路径规则（量词缺省）往返自动补 some（运行时缺省同口径）", () => {
    const wire = draftToRule(
      "self",
      {
        effect: "HIDE",
        conjunction: "AND",
        rows: [{ field: "items.stage", op: "EQ", value: "换件" }],
      },
      ROW_SET_CANDIDATES,
    );
    expect(
      ((wire.condition as Record<string, unknown>).conditions as Record<string, unknown>[])[0],
    ).toHaveProperty("quantifier", "some");
  });
});

describe("operatorsFor（原仓 form-runtime 注册表语义就近承接，剔除 BETWEEN）", () => {
  test("COMMON 基座 + string 系 CONTAINS 扩 / multi 系 HAS_* 扩 / 序系 GT/LTE 扩", () => {
    expect(operatorsFor("string")).toContain("CONTAINS");
    expect(operatorsFor("richtext")).toContain("NOT_CONTAINS");
    expect(operatorsFor("enum_multi")).toEqual(
      expect.arrayContaining(["HAS_ANY", "HAS_ALL", "NOT_HAS"]),
    );
    expect(operatorsFor("money")).toEqual(expect.arrayContaining(["GT", "GTE", "LT", "LTE"]));
  });

  test("boolean 仅 EQ；geo_point/attachment/subtable 仅空值判定；全集无 BETWEEN", () => {
    expect(operatorsFor("boolean")).toEqual(["EQ"]);
    expect(operatorsFor("geo_point")).toEqual(["EMPTY", "NOT_EMPTY"]);
    const all = (
      [
        "string",
        "integer",
        "decimal",
        "money",
        "date",
        "datetime",
        "enum_multi",
        "boolean",
        "geo_point",
      ] as const satisfies readonly DataType[]
    ).flatMap((dataType) => [...operatorsFor(dataType)]);
    expect(all).not.toContain("BETWEEN");
  });
});

describe("ruleSummary（只读单行摘要）", () => {
  test("效果 + 条件行拼装；量词前缀仅在点分条件源出示", () => {
    const condition = {
      kind: "group",
      conjunction: "AND",
      conditions: [
        { kind: "condition", field: "items.stage", op: "EQ", value: "换件", quantifier: "some" },
        { kind: "condition", field: "locked", op: "EQ", value: false },
      ],
    };
    const text = ruleSummary("self", "HIDE", condition);
    expect(text).toContain("self");
    expect(text).toContain("隐藏");
    expect(text).toContain("items.stage EQ 换件");
    expect(text).toContain("locked EQ false");
    expect(text).toContain("存在行满足：");
    expect(text).toContain(" 且 ");
  });

  test("解析失败形态原样 JSON 串；未知效果回原始值", () => {
    expect(ruleSummary("self", "WEIRD", "junk")).toContain('"junk"');
    expect(ruleSummary("self", "WEIRD", "junk")).toContain("WEIRD");
  });
});
