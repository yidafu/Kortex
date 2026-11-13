/**
 * 设计态字段树 ⇄ 扁平草稿行 双向转换（原 apps/web lib/forms-api.ts :336-417 与 :163-181
 * 收编——树扁转换与读侧过滤同源单点，§6-5；权威 = 表单设计器核心设计 §2-10-4⑤⑥）。
 * wire 契约 = 服务端 RenderPackageComposer.toFieldDef 同构：fieldConfig 经 withoutEmptyValues
 * 平铺进 ext_json 并合流 widgetConfig 子对象；rowsToFields 孤儿行归主表尾（防脏数据丢字段）。
 */

import type { DataType, FormFieldDef } from "@kortex/form-runtime";

/** 草稿字段行（扁平形态：子表列经 parentFieldKey 关联，与 kx_form_field 行同构） */
export interface FormFieldRow {
  fieldKey: string;
  parentFieldKey: string | null;
  label: string;
  dataType: DataType;
  widget: string;
  required: boolean;
  readonly: boolean;
  hidden: boolean;
  dictKey: string | null;
  dictLeafOnly: boolean;
  semanticRole: string | null;
  sensitiveLevel: string | null;
  sortNo: number;
  /** 内容块归属（R13 §4.14.1——FormFieldDef.group ↔ wire groupName；null = 未归属） */
  groupName: string | null;
  /** 字段级业务配置 + 组件配置项（kx_form_field.ext_json：fieldConfig 平铺 + widgetConfig 子对象） */
  extJson: ({ widgetConfig?: Record<string, unknown> } & Record<string, unknown>) | null;
  /** 已废弃标记（随下版移除引用；渲染划线置灰） */
  deprecated?: boolean;
}

/**
 * 空值键剔除（undefined / null / 空串 / 空数组四类不落 ext_json——服务端按键存在性
 * 判定规则启用，BusinessValidationRule 对齐；§1-4 写通道二分的保存侧语义）。
 */
export function withoutEmptyValues(
  config: Record<string, unknown> | undefined,
): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(config ?? {})) {
    if (value === undefined || value === null || value === "") continue;
    if (Array.isArray(value) && value.length === 0) continue;
    out[key] = value;
  }
  return out;
}

/** 设计态字段树 → 扁平草稿行：深度优先 walk（parentFieldKey 关联）+ sortNo = 同级 index+1 */
export function fieldsToRows(fields: readonly FormFieldDef[]): FormFieldRow[] {
  const rows: FormFieldRow[] = [];
  const walk = (defs: readonly FormFieldDef[], parentKey: string | null): void => {
    defs.forEach((field, index) => {
      const fieldConfig = withoutEmptyValues(field.fieldConfig);
      const widgetConfig = field.widgetConfig ?? {};
      const hasWidgetConfig = Object.keys(widgetConfig).length > 0;
      const hasFieldConfig = Object.keys(fieldConfig).length > 0;
      rows.push({
        fieldKey: field.key,
        parentFieldKey: parentKey,
        label: field.label,
        dataType: field.dataType,
        widget: field.widget,
        required: field.required === true,
        readonly: field.readonly === true,
        hidden: field.hidden === true,
        dictKey: field.dictKey ?? null,
        dictLeafOnly: field.dictLeafOnly === true,
        semanticRole: field.semanticRole ?? null,
        sensitiveLevel: field.sensitiveLevel ?? null,
        sortNo: index + 1,
        groupName: field.group ?? null,
        ...(hasFieldConfig || hasWidgetConfig
          ? { extJson: { ...fieldConfig, ...(hasWidgetConfig ? { widgetConfig } : {}) } }
          : { extJson: null }),
      });
      if (field.children?.length) walk(field.children, field.key);
    });
  };
  walk(fields, null);
  return rows;
}

function rowSort(a: FormFieldRow, b: FormFieldRow): number {
  return a.sortNo - b.sortNo;
}

/** 扁平草稿行 → 设计态字段树（sortNo 排序 → byKey 建节点 → 二扫挂树；孤儿行归主表尾） */
export function rowsToFields(rows: readonly FormFieldRow[]): FormFieldDef[] {
  const sorted = [...rows].sort(rowSort);
  const byKey = new Map<string, FormFieldDef>();
  const roots: FormFieldDef[] = [];
  for (const row of sorted) {
    const ext = row.extJson ?? {};
    const { widgetConfig, ...fieldConfig } = ext as Record<string, unknown> & {
      widgetConfig?: Record<string, unknown>;
    };
    byKey.set(row.fieldKey, {
      key: row.fieldKey,
      label: row.label,
      dataType: row.dataType,
      widget: row.widget,
      required: row.required,
      readonly: row.readonly,
      hidden: row.hidden,
      dictKey: row.dictKey ?? undefined,
      dictLeafOnly: row.dictLeafOnly || undefined,
      semanticRole: row.semanticRole ?? undefined,
      sensitiveLevel: (row.sensitiveLevel ?? undefined) as FormFieldDef["sensitiveLevel"],
      // 块归属（R13）：null 不落键（wire 面零残键——非 group: undefined 置位）
      ...(row.groupName != null ? { group: row.groupName } : {}),
      ...(Object.keys(fieldConfig).length > 0
        ? { fieldConfig: fieldConfig as FormFieldDef["fieldConfig"] }
        : {}),
      ...(widgetConfig && Object.keys(widgetConfig).length > 0 ? { widgetConfig } : {}),
      ...(row.dataType === "subtable" ? { children: [] } : {}),
    });
  }
  for (const row of sorted) {
    const def = byKey.get(row.fieldKey);
    if (!def) continue;
    const parent = row.parentFieldKey ? byKey.get(row.parentFieldKey) : undefined;
    if (parent && parent.children) parent.children.push(def);
    else roots.push(def);
  }
  return roots;
}

/**
 * 废弃行过滤（C-04 双闸读侧）：deprecated 行剔除；废弃子表容器的存活列联动剔除
 * （否则经孤儿归位在主表尾复活）。父链 intact 的孤儿行仍交 rowsToFields 归位
 * （防脏数据丢字段的既有语义）。与后端缺席置废弃构成双闸（key 永不复用）。
 */
export function filterDeprecatedRows(rows: readonly FormFieldRow[]): FormFieldRow[] {
  if (!rows.some((row) => row.deprecated === true)) return [...rows];
  const droppedKeys = new Set(
    rows.filter((row) => row.deprecated === true).map((row) => row.fieldKey),
  );
  // 逐层级联：父键落入已剔除集合的行连带剔除（子表 → 孙表两层足够，循环至不动点兜底）
  let kept = rows.filter((row) => !droppedKeys.has(row.fieldKey));
  let grew = true;
  while (grew) {
    grew = false;
    const next: FormFieldRow[] = [];
    for (const row of kept) {
      if (row.parentFieldKey != null && droppedKeys.has(row.parentFieldKey)) {
        droppedKeys.add(row.fieldKey);
        grew = true;
        continue;
      }
      next.push(row);
    }
    kept = next;
  }
  return kept;
}
