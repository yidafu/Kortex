/**
 * 联动规则 parse/serialize 纯函数段（原 property-linkage-rule.io.ts 193 行承接；
 * 权威 = 表单设计器核心设计 §2-3 linkage 行 + §2-10-4⑦，落点 = §2-10-1 model/linkage 行）。
 *
 * 条件形态 = {kind:"group", conjunction, conditions:[leaf]}，与线格式同构；草稿态
 * （RuleDraft）为编辑器中间形态，解析（parseCondition）失败（嵌套组/缺字段行/非法形态）
 * 返回 null 走只读保留（ruleSummary 单行 + 移除钮，不误改）。
 *
 * 线格式偏离注记：本文件 LinkageEffect / ConditionOperator 承原仓大写五效果 / 16 操作符
 * 形态（§2-10-3 类型契约照抄）；form-runtime 运行时引擎同名类型为小写引擎模型
 * （hide/show + eq/ne 八算子——K2 收口形态），两者非同一体：设计态 fieldConfig.linkage
 * 存原仓线格式，运行态映射归渲染包组装（服务端权威）。后端发布校验 #8 对联动 DSL 形态
 * 不预设（Check08Conditions 递归收集 field 键），形态随 P5.3 属性卡批联裁定稿。
 *
 * 操作符注册表（operatorsFor）：form-runtime 白名单无每 dataType 操作符表（K2 引擎仅
 * LeafOperator 八算子）——按原仓 form-runtime condition.ts OPERATORS_BY_DATA_TYPE 语义
 * 就近落本包，剔除 BETWEEN（双值形态不提供单值输入面，§2-3 linkage 行）。
 */

import { i18next } from "@kortex/i18n";
import type { DataType, RowQuantifier } from "@kortex/form-runtime";

/** 联动效果（线格式大写五值——§2-10-3 类型契约；与 form-runtime 引擎小写模型非同一体） */
export type LinkageEffect = "HIDE" | "SHOW" | "DISABLE" | "ENABLE" | "REQUIRED";

export const EFFECT_OPTIONS: { value: LinkageEffect; labelKey: string }[] = [
  { value: "HIDE", labelKey: "design.forms.effectHide" },
  { value: "SHOW", labelKey: "design.forms.effectShow" },
  { value: "DISABLE", labelKey: "design.forms.effectDisable" },
  { value: "ENABLE", labelKey: "design.forms.effectEnable" },
  { value: "REQUIRED", labelKey: "design.forms.effectRequired" },
];

/** 条件值类型（线格式；集合形态不收布尔——布尔仅 EQ） */
export type ConditionValue = string | number | boolean | null | Array<string | number>;

/** 条件叶子算子（原仓 16 算子剔除 BETWEEN——双值形态不提供单值输入面） */
export type ConditionOperator =
  | "EQ"
  | "NE"
  | "IN"
  | "NOT_IN"
  | "EMPTY"
  | "NOT_EMPTY"
  | "CONTAINS"
  | "NOT_CONTAINS"
  | "GT"
  | "GTE"
  | "LT"
  | "LTE"
  | "HAS_ANY"
  | "HAS_ALL"
  | "NOT_HAS";

const COMMON_OPS = ["EQ", "NE", "IN", "NOT_IN", "EMPTY", "NOT_EMPTY"] as const;
const ORDERABLE_OPS = ["GT", "GTE", "LT", "LTE"] as const;

/** 各 dataType 可用操作符（发布校验第 8 项的前端对齐面；设计器操作符下拉同源） */
const OPERATORS_BY_DATA_TYPE = {
  string: [...COMMON_OPS, "CONTAINS", "NOT_CONTAINS"],
  text: [...COMMON_OPS, "CONTAINS", "NOT_CONTAINS"],
  address: [...COMMON_OPS, "CONTAINS", "NOT_CONTAINS"],
  richtext: [...COMMON_OPS, "CONTAINS", "NOT_CONTAINS"],
  integer: [...COMMON_OPS, ...ORDERABLE_OPS],
  decimal: [...COMMON_OPS, ...ORDERABLE_OPS],
  money: [...COMMON_OPS, ...ORDERABLE_OPS],
  date: [...COMMON_OPS, ...ORDERABLE_OPS],
  datetime: [...COMMON_OPS, ...ORDERABLE_OPS],
  boolean: ["EQ"],
  enum: [...COMMON_OPS],
  person: [...COMMON_OPS],
  org: [...COMMON_OPS],
  region: [...COMMON_OPS],
  enum_multi: [...COMMON_OPS, "HAS_ANY", "HAS_ALL", "NOT_HAS"],
  person_multi: [...COMMON_OPS, "HAS_ANY", "HAS_ALL", "NOT_HAS"],
  org_multi: [...COMMON_OPS, "HAS_ANY", "HAS_ALL", "NOT_HAS"],
  geo_point: ["EMPTY", "NOT_EMPTY"],
  attachment: ["EMPTY", "NOT_EMPTY"],
  subtable: ["EMPTY", "NOT_EMPTY"],
} as const satisfies Record<DataType, readonly ConditionOperator[]>;

export function operatorsFor(dataType: DataType): readonly ConditionOperator[] {
  return OPERATORS_BY_DATA_TYPE[dataType] ?? [];
}

export interface CondRow {
  field: string;
  op: ConditionOperator;
  value: string;
  /** 行集聚合量词（rowSet 条件源可编辑；缺省 some） */
  quantifier?: RowQuantifier;
}

export interface RuleDraft {
  effect: LinkageEffect;
  conjunction: "AND" | "OR";
  rows: CondRow[];
}

export interface FieldCandidate {
  path: string;
  dataType: string;
  /** 行集聚合条件源（子表列路径）：求值端按量词对行集聚合 */
  rowSet?: boolean;
}

/* ---------- 包内文案（zh-CN 内置兜底——form-runtime messages.ts 同款先例） ---------- */

const BUILTIN_ZH_CN: Record<string, string> = {
  "design.forms.effectHide": "隐藏",
  "design.forms.effectShow": "显示",
  "design.forms.effectDisable": "禁用（只读）",
  "design.forms.effectEnable": "可编辑",
  "design.forms.effectRequired": "条件必填",
  "design.forms.conjunctionJoinAnd": " 且 ",
  "design.forms.conjunctionJoinOr": " 或 ",
  "design.forms.quantifierSome": "存在行满足",
  "design.forms.quantifierNone": "无行满足",
  "design.forms.quantifierEvery": "每行都满足",
  "design.forms.ruleSummary": "→ {{target}} {{effect}}（{{cond}}）",
};

function interpolate(template: string, params: Record<string, string | number>): string {
  return template.replace(/\{\{(\w+)\}\}/g, (match, name: string) =>
    name in params ? String(params[name]) : match,
  );
}

/** 包内文案查询（i18next 已初始化且宿主登记了键 → 宿主文案；否则内置 zh-CN 兜底） */
function message(key: string, params: Record<string, string | number> = {}): string {
  const builtin = BUILTIN_ZH_CN[key];
  if (i18next.isInitialized) {
    const translated = i18next.t(key, { defaultValue: builtin ?? key, ...params });
    if (typeof translated === "string" && translated !== key) return translated;
  }
  return builtin !== undefined ? interpolate(builtin, params) : key;
}

/** condition JSON → 单层组草稿；嵌套组/缺字段行返回 null（不可结构化编辑）。类型化条件值回读为草稿串（U10 critical-10：boolean→"true"/"false"、数组→逗号连接、数值→十进制串） */
export function parseCondition(condition: unknown): RuleDraft | null {
  if (!condition || typeof condition !== "object") return null;
  const node = condition as Record<string, unknown>;
  if (node.kind !== "group" || !Array.isArray(node.conditions)) return null;
  const conjunction = node.conjunction === "OR" ? "OR" : "AND";
  const rows: CondRow[] = [];
  for (const item of node.conditions) {
    const leaf = item as Record<string, unknown>;
    if (leaf.kind !== "condition" || typeof leaf.field !== "string" || leaf.field === "") {
      return null;
    }
    rows.push({
      field: leaf.field,
      op: (typeof leaf.op === "string" ? leaf.op : "EQ") as ConditionOperator,
      value: draftValueOf(leaf.value),
      quantifier:
        leaf.quantifier === "none" || leaf.quantifier === "every"
          ? leaf.quantifier
          : leaf.quantifier === "some"
            ? "some"
            : undefined,
    });
  }
  return { effect: "HIDE", conjunction, rows };
}

/** 类型化条件值 → 草稿串（parseCondition 回读面；数组按逗号连接、布尔按字面） */
function draftValueOf(value: unknown): string {
  if (value === undefined || value === null) return "";
  if (Array.isArray(value)) {
    return value
      .map((item) => (typeof item === "boolean" ? (item ? "true" : "false") : String(item)))
      .filter((text) => text !== "")
      .join(",");
  }
  if (typeof value === "boolean") return value ? "true" : "false";
  return String(value);
}

/** 草稿值 → 类型化条件值（U10 critical-10：条件引擎按类型语义求值——布尔/数值/集合
 * 类型化，存量字符串值由求值端归一兼容）。集合类操作符（IN/NOT_IN/HAS_*）按逗号、
 * 中文顿号分隔为数组；空串 = 无值（EMPTY/NOT_EMPTY 语义）。 */
export function conditionValueOf(
  dataType: string | undefined,
  op: ConditionOperator,
  raw: string,
): ConditionValue | undefined {
  const text = raw.trim();
  if (text === "") return undefined;
  if (op === "IN" || op === "NOT_IN" || op === "HAS_ANY" || op === "HAS_ALL" || op === "NOT_HAS") {
    // 集合类操作符期望集 = Array<string|number>（ConditionValue 数组形态不收布尔——布尔仅 EQ）
    const items = text
      .split(/[,，、]/)
      .map((item) => coerceScalar(dataType, item.trim()))
      .filter((item): item is string | number => item !== null && typeof item !== "boolean");
    return items;
  }
  return coerceScalar(dataType, text) ?? text;
}

/** 按 dataType 家族的标量类型化；不可解析返回 null（原样字符串由调用方兜底） */
export function coerceScalar(
  dataType: string | undefined,
  text: string,
): string | number | boolean | null {
  switch (dataType) {
    case "boolean":
      if (text === "true" || text === "1") return true;
      if (text === "false" || text === "0") return false;
      return null;
    case "integer":
    case "decimal":
    case "money": {
      const parsed = Number(text);
      return Number.isFinite(parsed) ? parsed : null;
    }
    default:
      return text === "" ? null : text;
  }
}

/** 草稿 → wire 形态（target = 规则宿主字段自身）；candidates 供按 dataType 类型化条件值，
 *  行集候选（子表列）携量词出线（缺省 some 显式落线，回读与运行时口径一致） */
export function draftToRule(
  target: string,
  draft: RuleDraft,
  candidates?: readonly FieldCandidate[],
): Record<string, unknown> {
  return {
    target,
    effect: draft.effect,
    condition: {
      kind: "group",
      conjunction: draft.conjunction,
      conditions: draft.rows.map((row) => {
        const candidate = candidates?.find((item) => item.path === row.field);
        const rowSet = candidate?.rowSet === true;
        return {
          kind: "condition",
          field: row.field,
          op: row.op,
          value: conditionValueOf(candidate?.dataType, row.op, row.value),
          ...(rowSet ? { quantifier: row.quantifier ?? "some" } : {}),
        };
      }),
    },
  };
}

export function ruleSummary(target: unknown, effect: unknown, condition: unknown): string {
  const parsed = parseCondition(condition);
  const effectText =
    EFFECT_OPTIONS.find((option) => option.value === effect)?.labelKey ?? String(effect ?? "?");
  const condText = parsed
    ? parsed.rows
        .map((row) => {
          const lead =
            row.field.includes(".") && row.quantifier
              ? `${message(QUANTIFIER_LABEL_KEYS[row.quantifier])}：`
              : "";
          return `${lead}${row.field} ${row.op} ${row.value}`;
        })
        .join(
          message(
            parsed.conjunction === "AND"
              ? "design.forms.conjunctionJoinAnd"
              : "design.forms.conjunctionJoinOr",
          ),
        )
    : JSON.stringify(condition);
  return message("design.forms.ruleSummary", {
    target: String(target ?? "?"),
    effect: effectText.startsWith("design.forms.") ? message(effectText) : effectText,
    cond: condText,
  });
}

/** 行集量词摘要文案键（点分条件源前缀展示） */
const QUANTIFIER_LABEL_KEYS: Record<RowQuantifier, string> = {
  some: "design.forms.quantifierSome",
  none: "design.forms.quantifierNone",
  every: "design.forms.quantifierEvery",
};
