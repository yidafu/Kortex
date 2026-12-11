/**
 * 渲染包准备辅助（非组件；原仓 render-package.ts 平移 + 真相归一改良）：
 * 值初始化（子表行展开/计算字段/静态默认值兜底）、字典选项展开、开放对象面容错
 * 投影——DynamicForm 渲染管线与应用页面（办理/详情）共用。
 */

import { defaultValueFor } from "../behavior/data-type-behavior";
import type { FieldValues } from "../condition/evaluate";
import { dictStructureOf, flattenDictOptions } from "../dict/dict";
import type { DefaultWidgetMap } from "../registry/form-meta";
import type {
  DictItem,
  DictOption,
  FormBlockDef,
  FormFieldDef,
  RenderPackage,
  SubtableData,
  ViewMode,
} from "../contract/schema";
import { isDataType, type DataType } from "../behavior/data-type";
import { collectDataTypes, collectDictKeys } from "../contract/schema";
import { PRIMARY_ROW_FLAG } from "../subtable/row-identity";

export { collectDataTypes, collectDictKeys };

/* ---------- 值初始化 ---------- */

export function initialValues(pkg: RenderPackage): FieldValues {
  const values: FieldValues = { ...pkg.data.main };
  // 子表数据按键索引（字段循环外建 Map；同 key 重复保留首个——与 Array.find 同语义）
  const subtablesByKey = new Map<string, SubtableData>();
  for (const item of pkg.data.subtables ?? []) {
    if (!subtablesByKey.has(item.key)) subtablesByKey.set(item.key, item);
  }
  for (const field of pkg.form.fields) {
    if (field.dataType === "subtable") {
      // 行浅拷贝展开：行身份 rowId 随行保留（草稿恢复/办理渲染的行集重提更新原行的锚）；
      // 主记录标记 isPrimary 按服务端 primaryRowId 打标（primarySwitch 行级切换的初始态，
      // 提交集构造时换写包级 rowOperations，不进单元格载荷）
      const subtable = subtablesByKey.get(field.key);
      values[field.key] = subtable
        ? subtable.rows.map((row) => ({
            ...row,
            ...(subtable.primaryRowId != null && row.rowId === subtable.primaryRowId
              ? { [PRIMARY_ROW_FLAG]: true }
              : {}),
          }))
        : [];
    } else if (field.semanticRole === "computed") {
      const computed = pkg.data.computed?.[field.key];
      if (computed !== undefined) values[field.key] = computed;
    } else if (values[field.key] === undefined || values[field.key] === null) {
      // 静态默认值兜底：服务端 data.main 无值时前端补初值
      // 显式空值（如用户清空的空串）不覆盖，默认值脚本由服务端求值后随 main 下发
      const fallback = defaultValueFor(field);
      if (fallback !== undefined) values[field.key] = fallback;
    }
  }
  return values;
}

export function optionsForField(
  pkg: RenderPackage,
  field: FormFieldDef,
  dictItems: Record<string, DictItem[]>,
): DictOption[] | undefined {
  if (!field.dictKey) return undefined;
  const items = dictItems[field.dictKey];
  if (!items) return undefined;
  const structure = dictStructureOf(pkg.dictRefs, field.dictKey) ?? "FLAT";
  return flattenDictOptions(items, structure, { leafOnly: field.dictLeafOnly === true });
}

/* ---------- 开放对象面容错投影 ---------- */

type Loose = Record<string, unknown>;

function asObject(value: unknown): Loose | null {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? (value as Loose)
    : null;
}

function str(source: Loose | null, ...keys: string[]): string | undefined {
  if (!source) return undefined;
  for (const key of keys) {
    const value = source[key];
    if (typeof value === "string" && value !== "") return value;
    if (typeof value === "number") return String(value);
  }
  return undefined;
}

function strArray(source: Loose | null, ...keys: string[]): string[] {
  if (!source) return [];
  for (const key of keys) {
    const value = source[key];
    if (Array.isArray(value))
      return value.filter((item): item is string => typeof item === "string");
  }
  return [];
}

/** 1..3 栅格数归一（列数 / 跨列共用；非法值返回 undefined → 渲染端缺省 1） */
function normalizeGrid(raw: unknown): number | undefined {
  if (typeof raw !== "number" || !Number.isFinite(raw)) return undefined;
  const value = Math.trunc(raw);
  return value >= 1 && value <= 3 ? value : undefined;
}

function coerceField(raw: unknown, defaultWidgets?: DefaultWidgetMap): FormFieldDef | null {
  const source = asObject(raw);
  if (!source) return null;
  const key = str(source, "key", "fieldKey", "field");
  if (!key) return null;
  const rawDataType = str(source, "dataType", "type") ?? "string";
  const dataType: DataType = isDataType(rawDataType) ? rawDataType : "string";
  const childrenRaw = Array.isArray(source.children) ? source.children : [];
  return {
    key,
    label: str(source, "label", "title", "name") ?? key,
    dataType,
    // widget 缺省按 dataType 默认组件（form-meta 注入；未注入维度回落 input 终端——D20 降级链）
    widget: str(source, "widget", "widgetKey") ?? defaultWidgets?.[dataType] ?? "input",
    required: source.required === true,
    readonly: source.readonly === true || source.readOnly === true,
    hidden: source.hidden === true,
    dictKey: str(source, "dictKey", "dict_key"),
    dictLeafOnly: source.dictLeafOnly === true,
    semanticRole: str(source, "semanticRole", "semantic_role"),
    sensitiveLevel: str(
      source,
      "sensitiveLevel",
      "sensitivityLevel",
    ) as FormFieldDef["sensitiveLevel"],
    sort: typeof source.sort === "number" ? source.sort : undefined,
    group: str(source, "group", "groupName"),
    span: normalizeGrid(source.span),
    placeholder: str(source, "placeholder"),
    fieldConfig: asObject(source.fieldConfig) ?? undefined,
    widgetConfig: asObject(source.widgetConfig) ?? undefined,
    children: childrenRaw.length
      ? childrenRaw
          .map((child) => coerceField(child, defaultWidgets))
          .filter((c): c is FormFieldDef => c !== null)
      : undefined,
  };
}

/** 块目录条目容错投影（blockKey 必带；title 缺省取 key；sortNo 缺省 0） */
function coerceBlock(raw: unknown): FormBlockDef | null {
  const source = asObject(raw);
  if (!source) return null;
  const blockKey = str(source, "blockKey", "block_key");
  if (!blockKey) return null;
  const sortNoRaw = typeof source.sortNo === "number" ? source.sortNo : source.sort_no;
  return {
    blockKey,
    title: str(source, "title", "name") ?? blockKey,
    sortNo: typeof sortNoRaw === "number" ? sortNoRaw : 0,
    columns: normalizeGrid(source.columns),
  };
}

/**
 * 块目录解析：按 sortNo 稳定排序（缺省 0，同值保持 wire 序
 * Array.prototype.sort 稳定性 ES2019+ 语义）；目录缺席 / 全部条目非法 / 空目录
 * → undefined（未分块，渲染结构零变化）。
 */
function coerceBlocks(raw: unknown): FormBlockDef[] | undefined {
  if (!Array.isArray(raw)) return undefined;
  const blocks = raw
    .map(coerceBlock)
    .filter((block): block is FormBlockDef => block !== null)
    .sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0));
  return blocks.length > 0 ? blocks : undefined;
}

/**
 * 开放对象面（spec {[key:string]:unknown}）→ RenderPackage 容错投影：字段名多键
 * 回落、dataType 封闭集外回落 string、widget 缺省按 dataType 默认组件（D20 降级链，
 * 默认组件真相 = form-meta 注入）。非对象或无有效字段定义时返回 null（调用方走空态，
 * 不造渲染包）。
 */
export function coerceRenderPackage(
  raw: unknown,
  fallbackViewMode: ViewMode = "TASK",
  options?: { defaultWidgets?: DefaultWidgetMap },
): RenderPackage | null {
  const source = asObject(raw);
  if (!source) return null;
  const form = asObject(source.form);
  const fieldsRaw = Array.isArray(form?.fields)
    ? form?.fields
    : Array.isArray(source.fields)
      ? source.fields
      : [];
  const fields = fieldsRaw
    .map((field) => coerceField(field, options?.defaultWidgets))
    .filter((f): f is FormFieldDef => f !== null);
  const ctx = asObject(source.nodeContext) ?? asObject(source.node_context) ?? {};
  // 零字段包放行条件 = 携带意见段（协作办理轻量渲染包：无表单字段、唯一输入面为审批
  // 意见）；既无字段又无意见段 = 真不可渲染（调用方走空态，不造渲染包）
  const commentCtx = asObject(ctx.comment);
  if (fields.length === 0 && !commentCtx) return null;

  const layoutRaw = form?.layout;
  const blocks = coerceBlocks(form?.blocks);
  const viewModeRaw = str(ctx, "viewMode", "view_mode");
  const viewMode: ViewMode =
    viewModeRaw === "START" || viewModeRaw === "HISTORY" || viewModeRaw === "TASK"
      ? viewModeRaw
      : fallbackViewMode;
  const rowOperationsRaw = asObject(ctx.rowOperations) ?? asObject(ctx.row_operations);

  const data = asObject(source.data) ?? {};
  const subtablesRaw = Array.isArray(data.subtables) ? data.subtables : [];

  return {
    bindingRef: {
      processDefKey:
        str(asObject(source.bindingRef), "processDefKey") ?? str(source, "processDefKey") ?? "",
      processVersion: Number(
        asObject(source.bindingRef)?.processVersion ?? source.processVersion ?? 0,
      ),
      nodeKey: str(asObject(source.bindingRef), "nodeKey") ?? str(source, "nodeKey") ?? "",
    },
    formRef: {
      formKey: str(asObject(source.formRef), "formKey") ?? str(source, "formKey") ?? "",
      formVersion: Number(asObject(source.formRef)?.formVersion ?? source.formVersion ?? 0),
      schemaVersion: Number(asObject(source.formRef)?.schemaVersion ?? source.schemaVersion ?? 0),
    },
    nodeContext: {
      viewMode,
      isHandler: ctx.isHandler === true,
      displayFields: strArray(ctx, "displayFields", "display_fields"),
      editableFields: strArray(ctx, "editableFields", "editable_fields"),
      rowOperations: rowOperationsRaw
        ? (rowOperationsRaw as RenderPackage["nodeContext"]["rowOperations"])
        : undefined,
      availableOperations: strArray(ctx, "availableOperations", "available_operations"),
      comment: asObject(ctx.comment)
        ? {
            fieldKey: str(asObject(ctx.comment), "fieldKey") ?? "comment",
            required: asObject(ctx.comment)?.required === true,
          }
        : undefined,
    },
    form: {
      layout: Array.isArray(layoutRaw) ? (layoutRaw as RenderPackage["form"]["layout"]) : undefined,
      blocks,
      fields,
    },
    data: {
      main: asObject(data.main) ?? asObject(source.mainData) ?? asObject(source.formData) ?? {},
      subtables: subtablesRaw
        .map((item): SubtableData | null => {
          const entry = asObject(item);
          const key = entry ? str(entry, "key") : undefined;
          if (!entry || !key) return null;
          return {
            key,
            primaryRowId: typeof entry.primaryRowId === "number" ? entry.primaryRowId : null,
            rows: Array.isArray(entry.rows) ? (entry.rows as Loose[]) : [],
          };
        })
        .filter((item): item is SubtableData => item !== null),
      variables: asObject(data.variables) ?? undefined,
      computed: asObject(data.computed) ?? undefined,
    },
    dictRefs: Array.isArray(source.dictRefs)
      ? (source.dictRefs as RenderPackage["dictRefs"])
      : undefined,
    linkage: Array.isArray(source.linkage)
      ? (source.linkage as RenderPackage["linkage"])
      : undefined,
    maskPolicy: Array.isArray(source.maskPolicy)
      ? source.maskPolicy
          .map(coerceMaskEntry)
          .filter((entry): entry is NonNullable<typeof entry> => entry !== null)
      : undefined,
  };
}

/** maskPolicy 条目容错投影（fieldPath/maskRuleKey 双键回落；缺键丢弃） */
function coerceMaskEntry(raw: unknown): { fieldPath: string; maskRuleKey: string } | null {
  const source = asObject(raw);
  if (!source) return null;
  const fieldPath = str(source, "fieldPath", "field_path");
  const maskRuleKey = str(source, "maskRuleKey", "mask_rule_key");
  if (!fieldPath || !maskRuleKey) return null;
  return { fieldPath, maskRuleKey };
}
