// 动态列单元格格式化（§2-11-⑪ formatCellBy 词典——cells 值 = 字符串化线格式，渲染解释
// 归前端；布尔本地化 / 时间截断 / 多值逗号拆解；字典列 dictLabelsOf 解析随 WB4 IT 挂账，
// 现阶段原值直显）。
import type { DataSchemaColumn, DataRow } from "../runtime-client";
import { familyOf } from "./ops-matrix";

export interface CellView {
  /** 拆解后的展示令牌（多值列 >1 项 → 标签组；其余单项文本） */
  tokens: string[];
  /** 布尔列（是 / 否本地化后单项） */
  kind: "text" | "labels";
}

/** 行取值（缺列 → 空串） */
export function cellValueOf(row: DataRow, columnName: string): unknown {
  return row.cells?.[columnName];
}

/** 布尔线格式归一（true/"true"/"1"/"t" → true） */
function parseBool(value: unknown): boolean | null {
  if (typeof value === "boolean") return value;
  const raw = String(value ?? "")
    .trim()
    .toLowerCase();
  if (raw === "true" || raw === "1" || raw === "t") return true;
  if (raw === "false" || raw === "0" || raw === "f") return false;
  return null;
}

/** 时间截断（timestamp → `YYYY-MM-DD HH:mm`，date → `YYYY-MM-DD`） */
export function truncateTemporal(raw: string, family: string): string {
  const flat = raw.replace("T", " ");
  return family === "temporal" && flat.length >= 16 ? flat.slice(0, 16) : flat.slice(0, 10);
}

/** 单元格视图（列元数据 × 线值 → 渲染形态；i18n 由调用侧承担——本层返回令牌） */
export function formatCell(
  column: DataSchemaColumn,
  value: unknown,
  boolYes: string,
  boolNo: string,
): CellView {
  if (value === undefined || value === null || String(value) === "") {
    return { tokens: [], kind: "text" };
  }
  const family = familyOf(column.dataType);
  if (family === "boolean") {
    const parsed = parseBool(value);
    if (parsed === null) return { tokens: [String(value)], kind: "text" };
    return { tokens: [parsed ? boolYes : boolNo], kind: "text" };
  }
  const raw = String(value);
  if (family === "temporal") return { tokens: [truncateTemporal(raw, family)], kind: "text" };
  if (family === "multi") {
    const tokens = raw
      .split(",")
      .map((token) => token.trim())
      .filter((token) => token !== "");
    return { tokens: tokens.length > 0 ? tokens : [raw], kind: "labels" };
  }
  return { tokens: [raw], kind: "text" };
}
