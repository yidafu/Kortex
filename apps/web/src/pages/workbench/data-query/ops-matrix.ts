// 算子矩阵（§2-6-2 前端侧 OPS_BY_DATA_TYPE——与 Gateway requireOpTypeMatch 同口径；
// 后端伪类型映射实装前按 dataType 家族容错分类，WB4 IT 同源校准挂账）。
// 十算子封闭集：EQ,NE,CONTAINS,GT,GE,LT,LE,BETWEEN,IN,HAS_ANY。
import type { DataRowCondition } from "../runtime-client";

export type RowOp = DataRowCondition["op"];

export const ALL_OPS: readonly RowOp[] = [
  "EQ",
  "NE",
  "CONTAINS",
  "GT",
  "GE",
  "LT",
  "LE",
  "BETWEEN",
  "IN",
  "HAS_ANY",
];

export type DataTypeFamily = "text" | "multi" | "number" | "temporal" | "boolean" | "other";

const TEXTUAL = new Set([
  "string",
  "text",
  "enum",
  "address",
  "richtext",
  "region",
  "person",
  "org",
]);
const MULTI = new Set(["enum_multi", "person_multi", "org_multi"]);
const NUMERIC = new Set([
  "integer",
  "decimal",
  "money",
  "number",
  "smallint",
  "bigint",
  "numeric",
  "real",
  "double",
]);
const TEMPORAL = new Set(["date", "datetime", "timestamp", "timestamptz"]);

/** dataType → 家族（伪类型容错：小写归一 + PG 原始类型名兜底映射） */
export function familyOf(dataType: string): DataTypeFamily {
  const dt = dataType.trim().toLowerCase();
  if (MULTI.has(dt)) return "multi";
  if (TEXTUAL.has(dt)) return "text";
  if (NUMERIC.has(dt)) return "number";
  if (TEMPORAL.has(dt)) return "temporal";
  if (dt === "boolean" || dt === "bool") return "boolean";
  if (dt.startsWith("varchar") || dt.startsWith("character")) return "text";
  if (dt.startsWith("timestamp")) return "temporal";
  return "other";
}

const FAMILY_OPS: Record<DataTypeFamily, readonly RowOp[]> = {
  // 序关系须可排序列；文本算子须文本列（§2-6-2 requireOpTypeMatch 同口径）
  number: ["EQ", "NE", "GT", "GE", "LT", "LE", "BETWEEN", "IN"],
  temporal: ["EQ", "NE", "GT", "GE", "LT", "LE", "BETWEEN"],
  boolean: ["EQ", "NE"],
  // HAS_ANY = 逗号连接多值列精确令牌命中（BE :2340-2347）——multi 家族 + 文本列可携
  text: ["EQ", "NE", "CONTAINS", "IN", "HAS_ANY"],
  multi: ["EQ", "NE", "IN", "HAS_ANY"],
  other: ["EQ", "NE"],
};

/** 家族 → 可用算子集（条件控件矩阵） */
export function opsForFamily(family: DataTypeFamily): readonly RowOp[] {
  return FAMILY_OPS[family];
}

export function opsForDataType(dataType: string): readonly RowOp[] {
  return opsForFamily(familyOf(dataType));
}

/** 值基数（BETWEEN 恰二 / IN 1..100 / 其余恰一；空值拒） */
export function requiredArityOf(op: RowOp): number {
  return op === "BETWEEN" ? 2 : 1;
}

export interface ConditionDraft {
  field: string;
  op: RowOp;
  values: string[];
}

/** 单行条件校验（合法 = null；非法 = 文案键）——apply 闸门前置 */
export function validateDraftCondition(
  condition: ConditionDraft,
  queryable: boolean,
  allowedOps: readonly RowOp[],
): "invalidCondition" | "opMismatch" | "notQueryable" | null {
  if (!queryable) return "notQueryable";
  if (condition.field === "") return "invalidCondition";
  if (!allowedOps.includes(condition.op)) return "opMismatch";
  const trimmed = condition.values.map((value) => value.trim());
  if (trimmed.some((value) => value === "")) return "invalidCondition";
  if (condition.op === "IN" && trimmed.length > 100) return "invalidCondition";
  if (condition.values.length !== requiredArityOf(condition.op)) return "invalidCondition";
  return null;
}

/** 草稿行 → 契约条件（IN / HAS_ANY 逗号拆解；BETWEEN 双值保持序） */
export function toContractCondition(condition: ConditionDraft): DataRowCondition {
  const joined =
    condition.values.length === 1 ? splitTokenList(condition.values[0] ?? "") : condition.values;
  return { field: condition.field, op: condition.op, values: joined };
}

/** IN / HAS_ANY 逗号令牌拆解（逗号分隔多值单值框形态） */
export function splitTokenList(raw: string): string[] {
  return raw
    .split(",")
    .map((token) => token.trim())
    .filter((token) => token !== "");
}
