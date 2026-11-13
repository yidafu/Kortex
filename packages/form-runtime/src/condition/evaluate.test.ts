import { describe, expect, it } from "vitest";
import {
  evaluateCondition,
  evaluateLinkage,
  isEmptyForDataType,
  isConditionHit,
  type FieldValues,
} from "./evaluate";
import type { ConditionNode, LeafOperator, LinkageRule } from "./model";

const leaf = (fieldKey: string, operator: LeafOperator, value: unknown): ConditionNode => ({
  type: "leaf",
  fieldKey,
  operator,
  value,
});

describe("evaluateCondition 组合语义", () => {
  it("and：全子命中才真（空组恒真）", () => {
    const values: FieldValues = { a: 1, b: 2 };
    expect(evaluateCondition({ type: "and", children: [] }, values)).toBe(true);
    expect(
      evaluateCondition(
        { type: "and", children: [leaf("a", "eq", 1), leaf("b", "eq", 2)] },
        values,
      ),
    ).toBe(true);
    expect(
      evaluateCondition(
        { type: "and", children: [leaf("a", "eq", 1), leaf("b", "eq", 3)] },
        values,
      ),
    ).toBe(false);
  });

  it("or：任一子命中即真（空组恒假）", () => {
    const values: FieldValues = { a: 1 };
    expect(evaluateCondition({ type: "or", children: [] }, values)).toBe(false);
    expect(
      evaluateCondition({ type: "or", children: [leaf("a", "eq", 9), leaf("a", "eq", 1)] }, values),
    ).toBe(true);
  });

  it("not：取反", () => {
    expect(evaluateCondition({ type: "not", child: leaf("a", "eq", 1) }, { a: 1 })).toBe(false);
    expect(evaluateCondition({ type: "not", child: leaf("a", "eq", 2) }, { a: 1 })).toBe(true);
  });

  it("嵌套组合", () => {
    const node: ConditionNode = {
      type: "and",
      children: [
        leaf("a", "eq", 1),
        { type: "or", children: [leaf("b", "eq", 2), leaf("b", "eq", 3)] },
      ],
    };
    expect(evaluateCondition(node, { a: 1, b: 3 })).toBe(true);
    expect(evaluateCondition(node, { a: 1, b: 4 })).toBe(false);
  });
});

describe("evaluateCondition 叶子算子（行为对齐原仓冻结基线）", () => {
  it("eq：数字/字符串互通（looseCompare）", () => {
    expect(evaluateCondition(leaf("n", "eq", "5"), { n: 5 })).toBe(true);
    expect(evaluateCondition(leaf("n", "eq", 5), { n: "5" })).toBe(true);
    expect(evaluateCondition(leaf("s", "eq", "abc"), { s: "abc" })).toBe(true);
  });

  it("eq：布尔归一（存量 'true'/'false' 字符串）", () => {
    expect(evaluateCondition(leaf("b", "eq", "true"), { b: true })).toBe(true);
    expect(evaluateCondition(leaf("b", "eq", "false"), { b: false })).toBe(true);
    expect(evaluateCondition(leaf("b", "eq", false), { b: true })).toBe(false);
  });

  it("eq null = 空值判定（K2 叶子集空值语义）", () => {
    expect(evaluateCondition(leaf("s", "eq", null), { s: "" })).toBe(true);
    expect(evaluateCondition(leaf("s", "eq", null), { s: "x" })).toBe(false);
    expect(evaluateCondition(leaf("s", "ne", null), { s: "x" })).toBe(true);
    // 数组型空值（enum_multi）
    expect(evaluateCondition(leaf("m", "eq", null), { m: [] }, { m: "enum_multi" })).toBe(true);
  });

  it("ne：null 期望 = 非空判定", () => {
    expect(evaluateCondition(leaf("s", "ne", null), { s: "" })).toBe(false);
  });

  it("gt/ge/lt/le：数值直比与字符串字典序（日期 ISO 串）", () => {
    expect(evaluateCondition(leaf("n", "gt", 10), { n: 11 })).toBe(true);
    expect(evaluateCondition(leaf("n", "ge", 10), { n: 10 })).toBe(true);
    expect(evaluateCondition(leaf("n", "lt", 10), { n: 9 })).toBe(true);
    expect(evaluateCondition(leaf("n", "le", 10), { n: 11 })).toBe(false);
    expect(evaluateCondition(leaf("d", "ge", "2026-01-01"), { d: "2026-06-01" })).toBe(true);
    // 比较对象缺失（null）恒假
    expect(evaluateCondition(leaf("x", "gt", 1), {})).toBe(false);
  });

  it("in：数组成员比对（标量期望归一单元素集）", () => {
    expect(evaluateCondition(leaf("s", "in", ["a", "b"]), { s: "b" })).toBe(true);
    expect(evaluateCondition(leaf("s", "in", ["a", "b"]), { s: "c" })).toBe(false);
    expect(evaluateCondition(leaf("s", "in", "a"), { s: "a" })).toBe(true);
    expect(evaluateCondition(leaf("n", "in", ["1", "2"]), { n: 2 })).toBe(true);
  });

  it("contains：子串比对", () => {
    expect(evaluateCondition(leaf("s", "contains", "网"), { s: "一网统管" })).toBe(true);
    expect(evaluateCondition(leaf("s", "contains", "x"), { s: "abc" })).toBe(false);
  });
});

describe("子表列量词聚合（`父.子` 路径）", () => {
  const values: FieldValues = {
    items: [
      { qty: 5, level: "high" },
      { qty: 1, level: "low" },
    ],
  };

  it("缺省 some：任一行命中", () => {
    expect(evaluateCondition(leaf("items.qty", "gt", 3), values)).toBe(true);
    expect(evaluateCondition(leaf("items.qty", "gt", 9), values)).toBe(false);
  });

  it("every：全行命中", () => {
    const every: ConditionNode = {
      type: "leaf",
      fieldKey: "items.qty",
      operator: "gt",
      value: 0,
      quantifier: "every",
    };
    expect(evaluateCondition(every, values)).toBe(true);
    const everyHigh = { ...every, value: 3 } as const;
    expect(evaluateCondition(everyHigh, values)).toBe(false);
  });

  it("none：无行命中；空行集恒真", () => {
    const none: ConditionNode = {
      type: "leaf",
      fieldKey: "items.qty",
      operator: "gt",
      value: 9,
      quantifier: "none",
    };
    expect(evaluateCondition(none, values)).toBe(true);
    expect(evaluateCondition(none, { items: [] })).toBe(true);
    // 空行集 some 恒假
    expect(evaluateCondition(leaf("items.qty", "gt", 0), { items: [] })).toBe(false);
  });
});

describe("evaluateLinkage（any-of 聚合）", () => {
  const rules: LinkageRule[] = [
    { ruleKey: "r1", when: leaf("a", "eq", 1), effect: "hide", targetKey: "b" },
    { ruleKey: "r2", when: leaf("a", "eq", 1), effect: "required", targetKey: "c" },
    { ruleKey: "r3", when: leaf("a", "eq", 2), effect: "show", targetKey: "d" },
  ];

  it("命中规则聚合效果、未命中不聚合", () => {
    const effects = evaluateLinkage(rules, { a: 1 });
    expect(effects.hidden.has("b")).toBe(true);
    expect(effects.required.has("c")).toBe(true);
    expect(effects.shown.has("d")).toBe(false);
  });

  it("无规则 = 空效果", () => {
    const effects = evaluateLinkage(undefined, { a: 1 });
    expect(effects.hidden.size).toBe(0);
    expect(effects.required.size).toBe(0);
  });

  it("isConditionHit 便捷判定", () => {
    expect(isConditionHit(leaf("a", "eq", 1), { a: 1 })).toBe(true);
  });
});

describe("isEmptyForDataType", () => {
  it("geo_point 空对象为空", () => {
    expect(isEmptyForDataType("geo_point", {})).toBe(true);
    expect(isEmptyForDataType("geo_point", { lng: 1, lat: 2 })).toBe(false);
  });
  it("数组型空数组为空", () => {
    expect(isEmptyForDataType("enum_multi", [])).toBe(true);
    expect(isEmptyForDataType("enum_multi", ["a"])).toBe(false);
  });
  it("字符串 trim 后空串为空", () => {
    expect(isEmptyForDataType("string", "  ")).toBe(true);
    expect(isEmptyForDataType("integer", 0)).toBe(false);
  });
});
