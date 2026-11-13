/**
 * 设计态字段构建与组件兼容性（D20）：新增字段的默认组件取 form-meta 默认组件映射
 * （defaultWidgetMapOf 产物——原仓 defaultWidgetKeyFor 静态副本已随 FD4 单源废止，K2
 * 实名适配）；字段可用组件集 = ENABLED ∧ data_types ⊇ dataType ∧ 字典形态过滤
 * （tech M03 §4.2——静态选项字段仅适用 dict_structure 为空的条目）。
 * 权威 = 表单设计器核心设计 §2-10-1 model/schema 行 + §2-10-4④。
 */

import { i18next } from "@kortex/i18n";
import type {
  DataType,
  DefaultWidgetMap,
  DictStructure,
  FormFieldDef,
  SemanticRole,
  WidgetMeta,
} from "@kortex/form-runtime";

/** 字段键格式（M03 §4.2：小写字母开头，小写字母/数字/下划线，2–64 位）——属性面板与添加字段弹框共用 */
export const FIELD_KEY_PATTERN = "^[a-z][a-z0-9_]{1,63}$";
export const FIELD_KEY_REGEX = new RegExp(FIELD_KEY_PATTERN);

/** dataType 展示文案键（组件面板/画布标签用；zh-CN 内置兜底，宿主登记同名键即覆写） */
const DATA_TYPE_LABEL_KEYS: Record<string, string> = {
  string: "design.forms.dataTypeString",
  text: "design.forms.dataTypeText",
  integer: "design.forms.dataTypeInteger",
  decimal: "design.forms.dataTypeDecimal",
  money: "design.forms.dataTypeMoney",
  boolean: "design.forms.dataTypeBoolean",
  date: "design.forms.dataTypeDate",
  datetime: "design.forms.dataTypeDatetime",
  enum: "design.forms.dataTypeEnum",
  enum_multi: "design.forms.dataTypeEnumMulti",
  attachment: "design.forms.dataTypeAttachment",
  richtext: "design.forms.dataTypeRichtext",
  person: "design.forms.dataTypePerson",
  person_multi: "design.forms.dataTypePersonMulti",
  org: "design.forms.dataTypeOrg",
  org_multi: "design.forms.dataTypeOrgMulti",
  geo_point: "design.forms.dataTypeGeoPoint",
  address: "design.forms.dataTypeAddress",
  region: "design.forms.dataTypeRegion",
  subtable: "design.forms.dataTypeSubtable",
};

/** zh-CN 内置兜底（@kortex/i18n 资源随属性卡批扩充——form-runtime messages.ts 同款先例） */
const BUILTIN_ZH_CN: Record<string, string> = {
  "design.forms.dataTypeString": "单行文本",
  "design.forms.dataTypeText": "多行文本",
  "design.forms.dataTypeInteger": "整数",
  "design.forms.dataTypeDecimal": "小数",
  "design.forms.dataTypeMoney": "金额",
  "design.forms.dataTypeBoolean": "开关",
  "design.forms.dataTypeDate": "日期",
  "design.forms.dataTypeDatetime": "日期时间",
  "design.forms.dataTypeEnum": "单选",
  "design.forms.dataTypeEnumMulti": "多选",
  "design.forms.dataTypeAttachment": "附件",
  "design.forms.dataTypeRichtext": "富文本",
  "design.forms.dataTypePerson": "人员",
  "design.forms.dataTypePersonMulti": "多选人员",
  "design.forms.dataTypeOrg": "部门",
  "design.forms.dataTypeOrgMulti": "多选部门",
  "design.forms.dataTypeGeoPoint": "定位",
  "design.forms.dataTypeAddress": "地址",
  "design.forms.dataTypeRegion": "区域",
  "design.forms.dataTypeSubtable": "子表",
};

/** 包内文案查询（i18next 已初始化且宿主登记了键 → 宿主文案；否则内置 zh-CN 兜底） */
function message(key: string): string {
  const builtin = BUILTIN_ZH_CN[key];
  if (i18next.isInitialized) {
    const translated = i18next.t(key, { defaultValue: builtin ?? key });
    if (typeof translated === "string" && translated !== key) return translated;
  }
  return builtin ?? key;
}

/** dataType 展示文案：注册键走 i18n，未登记 dataType 原样回显 */
export function dataTypeLabel(dataType: string): string {
  const key = DATA_TYPE_LABEL_KEYS[dataType];
  return key ? message(key) : dataType;
}

/** 生成不冲突的字段键（draft 期可改，发布后不可改——M03 口径；全树拍平域避撞递增） */
export function nextFieldKey(fields: readonly FormFieldDef[]): string {
  const used = new Set(fields.map((field) => field.key));
  let index = fields.length + 1;
  while (used.has(`field_${index}`)) index += 1;
  return `field_${index}`;
}

export interface CreateFieldInput {
  dataType: DataType;
  fields: readonly FormFieldDef[];
  /** 组件面板指定 widget 时传入；缺省取默认组件映射该 dataType 维度 */
  widget?: string;
  /**
   * form-meta 默认组件映射（FD4 单源——应用层经 defaultWidgetMapOf 聚合产出后注入；
   * 未声明维度回落渲染终端兜底 input，与 resolveWidget 降级链同口径）
   */
  defaultWidgets?: DefaultWidgetMap;
  key?: string;
  label?: string;
  required?: boolean;
  dictKey?: string;
  semanticRole?: SemanticRole;
  /** 内容块归属（R13——块键非空时落 FormFieldDef.group；空串 = 未归属不落键） */
  group?: string;
}

export function createField(input: CreateFieldInput): FormFieldDef {
  const key = input.key ?? nextFieldKey(input.fields);
  const widget = input.widget ?? input.defaultWidgets?.[input.dataType] ?? "input";
  return {
    key,
    label: input.label ?? `${dataTypeLabel(input.dataType)}（${key}）`,
    dataType: input.dataType,
    widget,
    fieldConfig: {},
    ...(input.required === true ? { required: true } : {}),
    ...(input.dictKey !== undefined && input.dictKey !== "" ? { dictKey: input.dictKey } : {}),
    ...(input.semanticRole !== undefined ? { semanticRole: input.semanticRole } : {}),
    ...(input.group !== undefined && input.group !== "" ? { group: input.group } : {}),
    // 子表初始无列定义；列字段经画布/属性面板追加（分节表添加列入口）
    ...(input.dataType === "subtable" ? { children: [] } : {}),
  };
}

/** 字段的字典形态声明（设计器侧由用户在属性面板指定；未绑字典返回 undefined） */
export interface DictBinding {
  dictKey: string;
  structure: DictStructure;
}

export function compatibleWidgets(
  widgets: readonly WidgetMeta[],
  field: Pick<FormFieldDef, "dataType" | "dictKey">,
  dictBinding?: DictBinding,
): WidgetMeta[] {
  return widgets.filter((widget) => {
    if (widget.status !== "ENABLED") return false;
    if (!widget.dataTypes.includes(field.dataType)) return false;
    if (widget.dictStructure == null) return true;
    return (
      field.dictKey !== undefined &&
      dictBinding !== undefined &&
      widget.dictStructure === dictBinding.structure
    );
  });
}
