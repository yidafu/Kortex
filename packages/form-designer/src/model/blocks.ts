/**
 * 内容块目录操作基元（R13 §4.14.1——块 = form schema 一等结构单元；权威 = 表单域
 * 核心设计 §4.14 + 表单设计器核心设计 §2-11）。对齐 field-tree.ts 基元风格：全部
 * 产出新数组 / 新树（受控 schema 不可变更新），越界键原样返回副本。
 *
 * 块目录序 = sortNo 序（缺省 0）；增删移后 sortNo 按结果下标重整（index+1 规范式），
 * 渲染包消费侧按 sortNo 稳定排序（engine/field-states.expandBlockSections）。
 * 字段归属载体 = FormFieldDef.group（↔ wire groupName）：仅主表根级（含子表容器）
 * 持有归属——R13-d 子表整块不拆半，容器下叶子不要求归属。
 */

import type { FormBlockDef, FormFieldDef } from "@kortex/form-runtime";
import { updateAt, type FieldPath } from "./field-tree";

/* ---------- 目录维护（add / rename / remove / reorder） ---------- */

/** 生成不冲突的块键（block_N 递增，全目录避撞） */
export function nextBlockKey(blocks: readonly FormBlockDef[]): string {
  const used = new Set(blocks.map((block) => block.blockKey));
  let index = blocks.length + 1;
  while (used.has(`block_${index}`)) index += 1;
  return `block_${index}`;
}

/** sortNo 规范式重整：按现数组下标重排 sortNo = index + 1（目录操作收尾统一调用） */
function renumber(blocks: readonly FormBlockDef[]): FormBlockDef[] {
  return blocks.map((block, index) => ({ ...block, sortNo: index + 1 }));
}

/** 新增块（尾部追加；空标题回落块键） */
export function addBlock(blocks: readonly FormBlockDef[], title: string): FormBlockDef[] {
  const blockKey = nextBlockKey(blocks);
  return renumber([
    ...blocks,
    { blockKey, title: title.trim() === "" ? blockKey : title.trim(), sortNo: blocks.length + 1 },
  ]);
}

/** 重命名（键不可改——绑定锚稳定标识；未命中键原样返回副本） */
export function renameBlock(
  blocks: readonly FormBlockDef[],
  blockKey: string,
  title: string,
): FormBlockDef[] {
  const next = title.trim();
  if (next === "") return [...blocks];
  return blocks.map((block) => (block.blockKey === blockKey ? { ...block, title: next } : block));
}

/**
 * 块内根级字段清点（含子表容器——R13-d 容器整块；列字段不属块不计）。
 * blockFields 的归属判据 = field.group === blockKey。
 */
export function blockFields(
  fields: readonly FormFieldDef[],
  blockKey: string,
): { field: FormFieldDef; path: FieldPath }[] {
  const hits: { field: FormFieldDef; path: FieldPath }[] = [];
  fields.forEach((field, index) => {
    if (field.group === blockKey) hits.push({ field, path: [index] });
  });
  return hits;
}

/** 块是否为空（删除钮禁用态的判据） */
export function isBlockEmpty(fields: readonly FormFieldDef[], blockKey: string): boolean {
  return !fields.some((field) => field.group === blockKey);
}

/** 删除块（仅空块可删——非空 / 未命中键原样返回副本；删后 sortNo 重整） */
export function removeBlock(
  blocks: readonly FormBlockDef[],
  blockKey: string,
  fields: readonly FormFieldDef[],
): FormBlockDef[] {
  if (!blocks.some((block) => block.blockKey === blockKey)) return [...blocks];
  if (!isBlockEmpty(fields, blockKey)) return [...blocks];
  return renumber(blocks.filter((block) => block.blockKey !== blockKey));
}

/** 块上移 / 下移（±1 邻位交换；首尾越界 / 未命中键原样返回副本；sortNo 重整） */
export function reorderBlocks(
  blocks: readonly FormBlockDef[],
  blockKey: string,
  direction: -1 | 1,
): FormBlockDef[] {
  const index = blocks.findIndex((block) => block.blockKey === blockKey);
  if (index < 0) return [...blocks];
  const target = index + direction;
  if (target < 0 || target >= blocks.length) return [...blocks];
  const next = [...blocks];
  const [moved] = next.splice(index, 1);
  if (moved === undefined) return [...blocks];
  next.splice(target, 0, moved);
  return renumber(next);
}

/* ---------- 归属查询与迁移 ---------- */

/** 字段查归属（field.group → 目录条目；未归属 / 悬空引用 → undefined） */
export function blockOf(
  field: Pick<FormFieldDef, "group">,
  blocks: readonly FormBlockDef[],
): FormBlockDef | undefined {
  if (field.group === undefined) return undefined;
  return blocks.find((block) => block.blockKey === field.group);
}

/**
 * 字段改归属（moveFieldToBlock）：仅主表根级路径放行（path 长度 1——根字段与子表
 * 容器；列位 / 更深路径属容器块，不持有归属，原样返回副本）。blockKey null = 移出块
 * （group 键摘除 → 未分组）。
 */
export function moveFieldToBlock(
  fields: readonly FormFieldDef[],
  path: FieldPath,
  blockKey: string | null,
): FormFieldDef[] {
  const [head, ...rest] = path;
  if (head === undefined || rest.length > 0) return [...fields];
  const field = fields[head];
  if (field === undefined) return [...fields];
  if (blockKey === null) {
    if (field.group === undefined) return [...fields];
    // 移出块 = group 键摘除（非置 undefined——wire 面零残键）
    const { group: _omitted, ...base } = field;
    return updateAt(fields, path, base as FormFieldDef);
  }
  if (field.group === blockKey) return [...fields];
  return updateAt(fields, path, { ...field, group: blockKey });
}

/* ---------- 呈现投影（FieldListCard 块分节消费） ---------- */

/** 块分节投影条目：block null = 「未分组」兜底节（恒在尾部，空节也出——增块入口） */
export interface BlockFieldGroup {
  block: FormBlockDef | null;
  items: { field: FormFieldDef; path: FieldPath }[];
}

/**
 * 根级字段按块目录分节（目录序 = sortNo 稳定序）；无 group / group 悬空的字段入
 * 尾部「未分组」节（R13 发布预检呈现——后端 Check13 为权威，前端标红非权威）。
 * 目录缺席（undefined）→ null（未分块模式，调用方走既有整段呈现）。
 */
export function blockGroups(
  fields: readonly FormFieldDef[],
  blocks: readonly FormBlockDef[] | undefined,
): BlockFieldGroup[] | null {
  if (blocks === undefined) return null;
  const ordered = [...blocks].sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0));
  const buckets = new Map<string, { field: FormFieldDef; path: FieldPath }[]>(
    ordered.map((block) => [block.blockKey, []]),
  );
  const ungrouped: { field: FormFieldDef; path: FieldPath }[] = [];
  fields.forEach((field, index) => {
    const path: FieldPath = [index];
    const bucket = field.group !== undefined ? buckets.get(field.group) : undefined;
    (bucket ?? ungrouped).push({ field, path });
  });
  const groups: BlockFieldGroup[] = ordered.map((block) => ({
    block,
    items: buckets.get(block.blockKey) ?? [],
  }));
  groups.push({ block: null, items: ungrouped });
  return groups;
}
