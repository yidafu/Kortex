/**
 * 子表行身份单点（§3.2-6 Composite——RowIdentity 语义单点）。
 *
 * rowId（携 = 更新、缺省 = 新增）与 isPrimary（主记录标记）语义原散三处
 * （normalize 行投影 / render-package 行构建 / 子表组件），收口为单点常量与判定；
 * 三消费面共用（pipeline buildPayload / engine render-package / subtable 组件）。
 */

import type { FormFieldDef } from "../contract/schema";

/** 主记录行标记（行内保留键；提交集构造时换写包级 rowOperations，不进单元格载荷） */
export const PRIMARY_ROW_FLAG = "isPrimary";

/** 行身份键名（服务端行主键；字段列不得遮蔽——children 含同名键时跳过该列） */
export const ROW_ID_KEY = "rowId";

export interface RowLike {
  rowId?: unknown;
  [key: string]: unknown;
}

/** 行是否携服务端身份（携 = 更新原行、缺省 = 新增行） */
export function isExistingRow(row: RowLike): boolean {
  return row.rowId !== undefined && row.rowId !== null;
}

/** 行的数值 rowId（主记录切换目标行寻址用；非数值返回 undefined） */
export function numericRowIdOf(row: RowLike): number | undefined {
  return typeof row.rowId === "number" ? row.rowId : undefined;
}

/** 主记录标记命中行（集内首个 isPrimary=true 的行；无标记返回 undefined） */
export function primaryFlagRowOf(rows: readonly unknown[]): RowLike | undefined {
  return rows.find(
    (row): row is RowLike =>
      row !== null && typeof row === "object" && (row as RowLike)[PRIMARY_ROW_FLAG] === true,
  );
}

/** 子表列字段中是否存在与行身份键同名的列（存在 = 该列被身份键遮蔽，读写跳过） */
export function childrenShadowRowId(children: readonly FormFieldDef[]): boolean {
  return children.some((child) => child.key === ROW_ID_KEY);
}
