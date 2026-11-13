/**
 * 字段树寻址与编辑基元（原 apps/web modeling/field-tree.ts 365 行收编——FD2 升包内 model/
 * 核心；权威 = 表单设计器核心设计 §2-7 分段表 + §2-10-4①②③）。
 * 路径 = 索引路径（key 跨层可重复，选中态以路径为准）：主表字段 [i]，
 * 子表列 [i, j]，孙表列 [i, j, k]；全部操作返回新数组（受控 schema 不可变更新）。
 * 原存储展示段（STANDARD_STORAGE / storageTypeText / numOf）不迁移——R6 storage 卡换轨
 * 绑定编辑器，列属性归表建模器（§2-4 废止面明细）。
 */

import type { FormFieldDef } from "@kortex/form-runtime";

// 语义角色字面量（form-runtime 契约常量未入导出面白名单——值与 contract/schema 同源）
const SEMANTIC_ROLE_DEADLINE = "deadline";
const SEMANTIC_ROLE_COMPUTED = "computed";

export type FieldPath = readonly number[];

function childrenOf(field: FormFieldDef): FormFieldDef[] {
  return field.children ?? ([] as FormFieldDef[]);
}

function withChildren(field: FormFieldDef, children: FormFieldDef[]): FormFieldDef {
  return { ...field, children };
}

export function findField(
  fields: readonly FormFieldDef[],
  path: FieldPath,
): FormFieldDef | undefined {
  const [head, ...rest] = path;
  if (head === undefined) return undefined;
  const field = fields[head];
  if (field === undefined) return undefined;
  if (rest.length === 0) return field;
  return findField(childrenOf(field), rest);
}

/** 容器的直接子字段清单：parentPath = null 即主表根清单 */
export function siblingsOf(
  fields: readonly FormFieldDef[],
  parentPath: FieldPath | null,
): readonly FormFieldDef[] {
  if (parentPath === null) return fields;
  const parent = findField(fields, parentPath);
  return parent ? childrenOf(parent) : [];
}

export function updateAt(
  fields: readonly FormFieldDef[],
  path: FieldPath,
  next: FormFieldDef,
): FormFieldDef[] {
  const [head, ...rest] = path;
  if (head === undefined) return [...fields];
  const field = fields[head];
  if (field === undefined) return [...fields];
  if (rest.length === 0) {
    return fields.map((item, index) => (index === head ? next : item));
  }
  return fields.map((item, index) =>
    index === head ? withChildren(item, updateAt(childrenOf(item), rest, next)) : item,
  );
}

export function removeAt(fields: readonly FormFieldDef[], path: FieldPath): FormFieldDef[] {
  const [head, ...rest] = path;
  if (head === undefined) return [...fields];
  const field = fields[head];
  if (field === undefined) return [...fields];
  if (rest.length === 0) return fields.filter((_, index) => index !== head);
  return fields.map((item, index) =>
    index === head ? withChildren(item, removeAt(childrenOf(item), rest)) : item,
  );
}

export function moveAt(
  fields: readonly FormFieldDef[],
  path: FieldPath,
  direction: -1 | 1,
): FormFieldDef[] {
  const [head, ...rest] = path;
  if (head === undefined) return [...fields];
  const field = fields[head];
  if (field === undefined) return [...fields];
  if (rest.length === 0) {
    const target = head + direction;
    if (target < 0 || target >= fields.length) return [...fields];
    const next = [...fields];
    const [moved] = next.splice(head, 1);
    if (moved === undefined) return [...fields];
    next.splice(target, 0, moved);
    return next;
  }
  return fields.map((item, index) =>
    index === head ? withChildren(item, moveAt(childrenOf(item), rest, direction)) : item,
  );
}

/** 向容器末尾追加字段：parentPath = null 追加到主表根；越界路径原样返回 */
export function appendAt(
  fields: readonly FormFieldDef[],
  parentPath: FieldPath | null,
  field: FormFieldDef,
): FormFieldDef[] {
  if (parentPath === null) return [...fields, field];
  const parent = findField(fields, parentPath);
  if (parent === undefined) return [...fields];
  return updateAt(fields, parentPath, withChildren(parent, [...childrenOf(parent), field]));
}

/**
 * 目标容器能否再建子表（D40：表单默认建模限两层 = 主表 + 子表，禁止嵌套）——
 * 仅主表根放行；子表列位一律封顶（Q-TC01-05）。
 * 已存量嵌套 schema 的展示仍由 tableSections level-2 分节承载，此处只封创建通道。
 */
export function canNestSubtable(parentPath: FieldPath | null): boolean {
  return parentPath === null;
}

/* ---------- 字段清单分节（主表 / 子表 / 孙表） ---------- */

export interface FieldRow {
  path: FieldPath;
  field: FormFieldDef;
  /** 展示键：子表列带容器点分前缀（devices.device_no） */
  displayKey: string;
  parentKey?: string;
}

export interface TableSection {
  /** 0 主表 / 1 子表 / 2 孙表 */
  level: 0 | 1 | 2;
  /** 容器字段键（主表 = null）；孙表容器以点分路径展示 */
  containerKey: string | null;
  /** 容器路径（主表 = null；添加列的落点） */
  containerPath: FieldPath | null;
  rows: FieldRow[];
}

export function tableSections(fields: readonly FormFieldDef[]): TableSection[] {
  const sections: TableSection[] = [];
  const mainRows: FieldRow[] = [];
  fields.forEach((field, i) => {
    if (field.dataType === "subtable") return;
    mainRows.push({ path: [i], field, displayKey: field.key });
  });
  sections.push({ level: 0, containerKey: null, containerPath: null, rows: mainRows });
  fields.forEach((field, i) => {
    if (field.dataType !== "subtable") return;
    const children = childrenOf(field);
    sections.push({
      level: 1,
      containerKey: field.key,
      containerPath: [i],
      rows: children.map((child, j) => ({
        path: [i, j],
        field: child,
        displayKey: `${field.key}.${child.key}`,
        parentKey: field.key,
      })),
    });
    children.forEach((child, j) => {
      if (child.dataType !== "subtable") return;
      sections.push({
        level: 2,
        containerKey: `${field.key}.${child.key}`,
        containerPath: [i, j],
        rows: childrenOf(child).map((grand, k) => ({
          path: [i, j, k],
          field: grand,
          displayKey: `${field.key}.${child.key}.${grand.key}`,
          parentKey: child.key,
        })),
      });
    });
  });
  return sections;
}

/** 全量字段统计（含子表列 / 孙表列；tables = 子表 + 孙表容器数） */
export function fieldStats(fields: readonly FormFieldDef[]): { total: number; tables: number } {
  let total = 0;
  let tables = 0;
  const walk = (list: readonly FormFieldDef[]): void => {
    for (const field of list) {
      total += 1;
      if (field.dataType === "subtable") {
        tables += 1;
        walk(childrenOf(field));
      }
    }
  };
  walk(fields);
  return { total, tables };
}

/** 全树拍平（主表 + 子表列 + 孙表列）——字段键唯一域与添加字段键预生成的输入 */
export function flattenFields(fields: readonly FormFieldDef[]): FormFieldDef[] {
  return fields.flatMap((field) => [
    field,
    ...(field.children ? flattenFields(field.children) : []),
  ]);
}

/**
 * 无列子表容器键（A-P2-05 定稿闸）：子表/孙表容器的直接子级无任何非 subtable 字段即视为
 * 无列（仅嵌套空孙表同判）——空容器推不出业务列表，定稿前必须补列或删除，不允许静默带过。
 */
export function emptyContainerKeys(fields: readonly FormFieldDef[]): string[] {
  const keys: string[] = [];
  const walk = (list: readonly FormFieldDef[]): void => {
    for (const field of list) {
      if (field.dataType !== "subtable") continue;
      const children = childrenOf(field);
      if (!children.some((child) => child.dataType !== "subtable")) keys.push(field.key);
      walk(children);
    }
  };
  walk(fields);
  return keys;
}

/* ---------- 业务语义标记汇总（右栏 SemanticMarksCard 消费） ---------- */

export interface SemanticSummary {
  deadlines: FieldRow[];
  computed: FieldRow[];
}

export function semanticSummary(fields: readonly FormFieldDef[]): SemanticSummary {
  const deadlines: FieldRow[] = [];
  const computed: FieldRow[] = [];
  const walk = (list: readonly FormFieldDef[], prefix: string, indices: FieldPath): void => {
    list.forEach((field, index) => {
      const path: FieldPath = [...indices, index];
      const displayKey = prefix === "" ? field.key : `${prefix}.${field.key}`;
      const row: FieldRow = { path, field, displayKey };
      if (field.semanticRole === SEMANTIC_ROLE_DEADLINE) deadlines.push(row);
      if (field.semanticRole === SEMANTIC_ROLE_COMPUTED) computed.push(row);
      if (field.children?.length) walk(field.children, displayKey, path);
    });
  };
  walk(fields, "", []);
  return { deadlines, computed };
}

/** 引用字典键去重清单（enum / enum_multi 字段的 dictKey；引用就绪度输入） */
export function referencedDictKeys(fields: readonly FormFieldDef[]): string[] {
  const keys = new Set<string>();
  const walk = (list: readonly FormFieldDef[]): void => {
    for (const field of list) {
      if (field.dictKey) keys.add(field.dictKey);
      if (field.children?.length) walk(field.children);
    }
  };
  walk(fields);
  return [...keys];
}

/* ---------- 选中路径随增删移修正 ---------- */

function isPrefix(prefix: FieldPath, path: FieldPath): boolean {
  return prefix.length <= path.length && prefix.every((value, index) => path[index] === value);
}

/** 删除后修正选中路径：落在被删子树内 → null；同父后续兄弟索引前移 */
export function adjustAfterRemove(
  selected: FieldPath | null,
  removed: FieldPath,
): FieldPath | null {
  if (selected === null) return null;
  if (isPrefix(removed, selected)) return null;
  const sameParent =
    selected.length === removed.length &&
    removed.slice(0, -1).every((value, index) => selected[index] === value);
  const lastIndex = removed.length - 1;
  if (sameParent && (selected[lastIndex] ?? 0) > (removed[lastIndex] ?? 0)) {
    return [...selected.slice(0, -1), (selected[lastIndex] ?? 0) - 1];
  }
  return selected;
}

/** 同父排序后修正选中路径：选中项即移动项或被越过的相邻项时交换索引 */
export function adjustAfterMove(
  selected: FieldPath | null,
  moved: FieldPath,
  direction: -1 | 1,
): FieldPath | null {
  if (selected === null) return selected;
  const sameParent =
    selected.length === moved.length &&
    moved.slice(0, -1).every((value, index) => selected[index] === value);
  if (!sameParent) return selected;
  const lastIndex = moved.length - 1;
  const movedIndex = moved[lastIndex] ?? -1;
  const selectedIndex = selected[lastIndex] ?? -1;
  if (selectedIndex === movedIndex) return [...selected.slice(0, -1), movedIndex + direction];
  if (selectedIndex === movedIndex + direction) return [...selected.slice(0, -1), movedIndex];
  return selected;
}
