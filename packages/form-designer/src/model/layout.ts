/**
 * 块栅格布局纯函数（列数 / 跨列）：
 * 块 columns = 1..3；字段 span 缺省 1、按所属块列数收窄。持久化载体 = layout_tree 的
 * `blocks[].columns` 与顶层 `fieldSpans:{fieldKey:span}`（字段行本身不落 span，
 * 设计态经 applyFieldSpans / fieldSpansOf 双向搬运）。
 */
import type { FormBlockDef, FormFieldDef } from "@kortex/form-runtime";

export const MAX_BLOCK_COLUMNS = 3;

/** 块列数（缺省 / 非法 = 1） */
export function blockColumnsOf(
  blocks: readonly FormBlockDef[] | undefined,
  blockKey: string | undefined,
): number {
  if (blockKey === undefined) return 1;
  const columns = (blocks ?? []).find((block) => block.blockKey === blockKey)?.columns;
  return columns !== undefined && columns >= 1 && columns <= MAX_BLOCK_COLUMNS ? columns : 1;
}

/** 跨列收窄（1..columns；非有限值回落 1） */
export function clampSpan(span: number | undefined, columns: number): number {
  const value = span === undefined || !Number.isFinite(span) ? 1 : Math.trunc(span);
  return Math.min(Math.max(value, 1), Math.max(columns, 1));
}

/** 设置块列数（越界收窄到 1..3；键不存在原样返回） */
export function setBlockColumns(
  blocks: readonly FormBlockDef[],
  blockKey: string,
  columns: number,
): FormBlockDef[] {
  const next = Math.min(Math.max(Math.trunc(columns), 1), MAX_BLOCK_COLUMNS);
  return blocks.map((block) => (block.blockKey === blockKey ? { ...block, columns: next } : block));
}

/** layout 字段跨列段 → 设计态字段树（递归；缺段字段保持原值） */
export function applyFieldSpans(
  fields: readonly FormFieldDef[],
  spans: Readonly<Record<string, number>>,
): FormFieldDef[] {
  return fields.map((field) => {
    const span = spans[field.key];
    return {
      ...field,
      ...(span !== undefined ? { span } : {}),
      ...(field.children !== undefined ? { children: applyFieldSpans(field.children, spans) } : {}),
    };
  });
}

/** 设计态字段树 → layout 字段跨列段（仅归属块且 span > 1 的字段；缺省 1 不落键） */
export function fieldSpansOf(fields: readonly FormFieldDef[]): Record<string, number> {
  const spans: Record<string, number> = {};
  const walk = (list: readonly FormFieldDef[]): void => {
    for (const field of list) {
      if (field.group !== undefined && field.span !== undefined && field.span > 1) {
        spans[field.key] = field.span;
      }
      if (field.children !== undefined) walk(field.children);
    }
  };
  walk(fields);
  return spans;
}

/** 按块列数收窄全树 span（块列数变更 / 字段改归属后调用；无 group 字段清掉 span） */
export function clampFieldSpans(
  fields: readonly FormFieldDef[],
  blocks: readonly FormBlockDef[] | undefined,
): FormFieldDef[] {
  return fields.map((field) => {
    const next: FormFieldDef = { ...field };
    if (field.group !== undefined) {
      const span = clampSpan(field.span, blockColumnsOf(blocks, field.group));
      if (span > 1) next.span = span;
      else delete next.span;
    } else {
      // 未归属块 = 不参与栅格，清掉残留 span（避免未分组节带跨列）
      delete next.span;
    }
    if (field.children !== undefined) {
      next.children = clampFieldSpans(field.children, blocks);
    }
    return next;
  });
}
