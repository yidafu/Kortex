/**
 * 绑定编辑纯函数（R6 storage 卡换轨 = 绑定编辑器的模型面；
 * 落点 = model/binding 行）。wire 形状 = openapi/design.yaml
 * FormFieldBinding（fieldKey/tableName/columnName——草案中 table/column 键名以
 * 契约为准，契约优先规则 1）。完备性口径 = 全部叶子字段（主表 + 子 / 孙列，容器字段除外）
 * 均有绑定；共表守门为呈现谓词——前端引导不替代后端 422 闸（R6 子裁定③）。
 */

import type { FormFieldDef } from "@kortex/form-runtime";
import { flattenFields, type FieldPath, type FieldRow } from "./field-tree";

/** 字段↔列绑定条目（kx_form_field_binding 前端投影——design.yaml FormFieldBinding 同构） */
export interface FieldBinding {
  fieldKey: string;
  tableName: string;
  columnName: string;
}

/** 叶子字段投影（主表 + 子 / 孙列，subtable 容器字段除外）——绑定段的行集与完备性求值输入 */
export function leafFields(fields: readonly FormFieldDef[]): FieldRow[] {
  const rows: FieldRow[] = [];
  const walk = (list: readonly FormFieldDef[], prefix: string, indices: FieldPath): void => {
    list.forEach((field, index) => {
      const path: FieldPath = [...indices, index];
      const displayKey = prefix === "" ? field.key : `${prefix}.${field.key}`;
      if (field.dataType !== "subtable") {
        rows.push({ path, field, displayKey });
      }
      if (field.children?.length) walk(field.children, displayKey, path);
    });
  };
  walk(fields, "", []);
  return rows;
}

/**
 * 绑定完备性求值：leafFields × bindings → unbound 集（未绑定叶子行——分节表标红 +
 * ReadinessCard 汇总计数的输入；发布前可见、不阻断编辑，发布校验拦截兜底）。
 */
export function bindingCompleteness(
  fields: readonly FormFieldDef[],
  bindings: readonly FieldBinding[],
): { unbound: FieldRow[] } {
  const boundKeys = new Set(bindings.map((binding) => binding.fieldKey));
  const unbound = leafFields(fields).filter((row) => !boundKeys.has(row.field.key));
  return { unbound };
}

/**
 * 共表守门呈现谓词：owner_form_key 非空且 ≠ 当前 form_key → 禁选 + 原因标注
 * （一表单族一表组——R6 子裁定③；本表单族历史版本同表 = 「续用」正常态放行）。
 */
export function tableOccupiedByOther(
  ownerFormKey: string | null | undefined,
  currentFormKey: string,
): boolean {
  return ownerFormKey != null && ownerFormKey !== "" && ownerFormKey !== currentFormKey;
}

/**
 * 保存前绑定裁剪（悬空行清理）：保留主表声明行（fieldKey=""）与当前字段树中仍存在的键。
 * 删字段/删容器后草稿里残留的绑定行不能再上送——后端整批替换会按「字段不存在」拒绝整次保存，
 * 原子保存下这会连带字段/布局一起回滚，表现为「删了字段就存不进去」。
 */
export function pruneBindings(
  fields: readonly FormFieldDef[],
  bindings: readonly FieldBinding[],
): FieldBinding[] {
  const alive = new Set(flattenFields(fields).map((field) => field.key));
  return bindings.filter((binding) => binding.fieldKey === "" || alive.has(binding.fieldKey));
}
