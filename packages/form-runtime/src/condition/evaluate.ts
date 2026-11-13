/**
 * 结构化联动条件求值器（FE §8.1 / D2 前端零表达式引擎）。
 *
 * 条件模型 = 字段 × 操作符 × 值，and/or/not 组合可嵌套、子表列路径携行集量词；
 * 多规则任一命中即生效（any-of）。求值语义行为对齐原仓 condition.ts（冻结基线）：
 * looseCompare 数字/字符串互通、布尔归一、集合 Set 化、子表行集投影聚合、
 * 空组保守取值（and 恒真 / or 恒假）。服务端校验判定一致性由测试锚定（M03 验收 3）。
 */

import type { DataType } from "../behavior/data-type";
import type {
  ConditionNode,
  DataTypeIndex,
  LinkageEffect,
  LinkageRule,
  RowQuantifier,
} from "./model";

export type FieldValues = Record<string, unknown>;

/** 联动效果聚合（any-of 命中目标集；hide > show / disable 优先由 field-states 落） */
export interface LinkageEffects {
  hidden: Set<string>;
  shown: Set<string>;
  disabled: Set<string>;
  enabled: Set<string>;
  required: Set<string>;
}

/* ---------- 空值与可比化（行为对齐原仓 condition.ts:58-96） ---------- */

/** 按 dataType 家族的空值判定（联动条件用；提交面空值判定见 behavior data-type-behavior） */
export function isEmptyForDataType(dataType: DataType, value: unknown): boolean {
  if (value === null || value === undefined) return true;
  switch (dataType) {
    case "enum_multi":
    case "person_multi":
    case "org_multi":
    case "attachment":
    case "subtable":
      return Array.isArray(value) ? value.length === 0 : true;
    case "geo_point":
      return typeof value !== "object" || Object.keys(value as object).length === 0;
    default:
      return typeof value === "string" ? value.trim() === "" : false;
  }
}

function toComparable(value: unknown): string | number | boolean | null {
  if (value === null || value === undefined) return null;
  if (typeof value === "string" || typeof value === "number" || typeof value === "boolean") {
    return value;
  }
  return null;
}

/**
 * 布尔归一（承原仓 U10 critical-10 兼容存量）：类型化条件值落 boolean，存量字符串
 * "true"/"false"/"1"/"0" 归一；不可归一返回 null。
 */
function toBoolComparable(value: unknown): boolean | null {
  if (typeof value === "boolean") return value;
  if (value === "true" || value === 1) return true;
  if (value === "false" || value === 0) return false;
  return null;
}

/** 数值/时间比较前的粗规范化：数字直比；两侧均为可解析数值串时按数值；否则按字符串字典序（ISO 日期串口径） */
function looseCompare(a: string | number | boolean, b: string | number | boolean): number {
  if (typeof a === "number" && typeof b === "number") return a - b;
  const na = typeof a === "string" && a.trim() !== "" ? Number(a) : NaN;
  const nb = typeof b === "string" && b.trim() !== "" ? Number(b) : NaN;
  if (!Number.isNaN(na) && !Number.isNaN(nb)) return na - nb;
  const sa = String(a);
  const sb = String(b);
  return sa < sb ? -1 : sa > sb ? 1 : 0;
}

/* ---------- 叶子求值 ---------- */

/** 期望值数组化（in 操作符；标量归一为单元素集——承原仓 IN 存量归一口径） */
function expectedList(expected: unknown): (string | number | boolean | null)[] {
  if (Array.isArray(expected)) return expected.map(toComparable);
  if (expected === undefined || expected === null || expected === "") return [];
  return [toComparable(expected)];
}

function evaluateLeafValue(
  leaf: Extract<ConditionNode, { type: "leaf" }>,
  dataType: DataType,
  raw: unknown,
): boolean {
  const op = leaf.operator;
  const expected = leaf.value;

  // eq null = 空值判定（K2 叶子集无 EMPTY 算子，空值语义经 eq/ne + null 期望值表达）
  if (expected === null || expected === undefined || expected === "") {
    const empty = isEmptyForDataType(dataType, raw);
    return op === "eq" ? empty : op === "ne" ? !empty : false;
  }

  if (op === "in") {
    const list = expectedList(expected);
    const actual = toComparable(raw);
    const hit =
      actual !== null && list.some((item) => item !== null && looseCompare(item, actual) === 0);
    return hit;
  }
  if (op === "contains") {
    const actual = raw === null || raw === undefined ? "" : String(raw);
    return actual.includes(String(expected));
  }

  const actual = toComparable(raw);
  const target = toComparable(expected);

  switch (op) {
    case "eq": {
      if (dataType === "boolean") {
        const actualBool = toBoolComparable(raw);
        const expectedBool = toBoolComparable(expected);
        if (actualBool !== null && expectedBool !== null) return actualBool === expectedBool;
        return Boolean(raw) === Boolean(expected);
      }
      return actual !== null && target !== null && looseCompare(actual, target) === 0;
    }
    case "ne": {
      if (dataType === "boolean") {
        const actualBool = toBoolComparable(raw);
        const expectedBool = toBoolComparable(expected);
        if (actualBool !== null && expectedBool !== null) return actualBool !== expectedBool;
        return Boolean(raw) !== Boolean(expected);
      }
      if (actual === null && target === null) return false;
      return actual === null || target === null || looseCompare(actual, target) !== 0;
    }
    case "gt":
    case "ge":
    case "lt":
    case "le": {
      if (actual === null || target === null) return false;
      const cmp = looseCompare(actual, target);
      if (op === "gt") return cmp > 0;
      if (op === "ge") return cmp >= 0;
      if (op === "lt") return cmp < 0;
      return cmp <= 0;
    }
    default:
      return false;
  }
}

/* ---------- 行集聚合量词（子表列条件源，承原仓 condition.ts:241-272） ---------- */

function quantifierOf(leaf: Extract<ConditionNode, { type: "leaf" }>): RowQuantifier {
  return leaf.quantifier === "none" || leaf.quantifier === "every" ? leaf.quantifier : "some";
}

/**
 * 行集取值：路径首段为子表行数组（`父.子…`）→ 逐行投影列路径取值；深层段再命中
 * 行数组（孙表）跨父行平铺。非行集路径返回 null（回落普通单值求值）。
 */
function rowValuesFor(values: FieldValues, fieldKey: string): unknown[] | null {
  const segments = fieldKey.split(".");
  const head = segments.length > 0 ? values[segments[0] as string] : undefined;
  if (segments.length < 2 || !Array.isArray(head)) return null;
  return projectPath(head, segments.slice(1));
}

/** 路径投影：数组段按行平铺（跨父行聚合），对象段按键下钻 */
function projectPath(source: unknown, segments: readonly string[]): unknown[] {
  const next = segments[0];
  if (next === undefined) return [source];
  if (Array.isArray(source)) return source.flatMap((row) => projectPath(row, segments));
  if (source === null || typeof source !== "object") return [];
  return projectPath((source as Record<string, unknown>)[next], segments.slice(1));
}

function aggregateQuantifier(
  quantifier: RowQuantifier,
  rows: readonly unknown[],
  leaf: Extract<ConditionNode, { type: "leaf" }>,
  dataType: DataType,
): boolean {
  if (rows.length === 0) return quantifier !== "some";
  const hits = rows.map((row) => evaluateLeafValue(leaf, dataType, row));
  if (quantifier === "none") return !hits.some(Boolean);
  if (quantifier === "every") return hits.every(Boolean);
  return hits.some(Boolean);
}

/* ---------- 树求值 ---------- */

/** 值形状推断（目标字段类型信息缺失时的兜底，如跨表条件） */
function inferDataType(value: unknown): DataType {
  if (Array.isArray(value)) return "enum_multi";
  if (typeof value === "boolean") return "boolean";
  return "string";
}

/**
 * 条件树求值。空组保守取值：and 恒真（无条件约束）、or 恒假（无命中可能）；
 * 子表列路径（`父.子`）先行集投影后按量词聚合。
 */
export function evaluateCondition(
  node: ConditionNode,
  values: FieldValues,
  dataTypes?: DataTypeIndex,
): boolean {
  switch (node.type) {
    case "and":
      return node.children.every((child) => evaluateCondition(child, values, dataTypes));
    case "or":
      return node.children.some((child) => evaluateCondition(child, values, dataTypes));
    case "not":
      return !evaluateCondition(node.child, values, dataTypes);
    case "leaf": {
      const rows = rowValuesFor(values, node.fieldKey);
      if (rows !== null) {
        const dataType = dataTypes?.[node.fieldKey] ?? inferDataType(rows[0]);
        return aggregateQuantifier(quantifierOf(node), rows, node, dataType);
      }
      const dataType = dataTypes?.[node.fieldKey] ?? inferDataType(values[node.fieldKey]);
      return evaluateLeafValue(node, dataType, values[node.fieldKey]);
    }
    default:
      return false;
  }
}

/* ---------- 联动规则求值（any-of：多规则任一命中即生效） ---------- */

/** 逐规则求值并按效果聚合目标字段；条件缺省（非法/未知）按未命中处理 */
export function evaluateLinkage(
  rules: readonly LinkageRule[] | undefined,
  values: FieldValues,
  dataTypes?: DataTypeIndex,
): LinkageEffects {
  const effects: LinkageEffects = {
    hidden: new Set(),
    shown: new Set(),
    disabled: new Set(),
    enabled: new Set(),
    required: new Set(),
  };
  if (!rules || rules.length === 0) return effects;
  for (const rule of rules) {
    if (!evaluateCondition(rule.when, values, dataTypes)) continue;
    collectEffect(rule.effect, rule.targetKey, effects);
  }
  return effects;
}

function collectEffect(effect: LinkageEffect, targetKey: string, effects: LinkageEffects): void {
  switch (effect) {
    case "hide":
      effects.hidden.add(targetKey);
      break;
    case "show":
      effects.shown.add(targetKey);
      break;
    case "disable":
      effects.disabled.add(targetKey);
      break;
    case "enable":
      effects.enabled.add(targetKey);
      break;
    case "required":
      effects.required.add(targetKey);
      break;
  }
}

/** 单条件便捷判定（设计器试算、测试沙箱复用） */
export function isConditionHit(
  node: ConditionNode,
  values: FieldValues,
  dataTypes?: DataTypeIndex,
): boolean {
  return evaluateCondition(node, values, dataTypes);
}
