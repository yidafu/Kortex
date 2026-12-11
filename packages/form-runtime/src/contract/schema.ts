/**
 * 字段/渲染包 schema 协议（原 types.ts 拆解——类型分层）。
 *
 * 字段名为 M05 技术设计顶层骨架与 M03 字段定义交换格式的直接转录；
 * 行为对齐原仓 types.ts（冻结基线）。dataType 封闭集常量归 behavior/data-type
 * （行为族归属），本模块经 import 消费。
 */

import type { DataType } from "../behavior/data-type";
import type { LinkageRule } from "../condition/model";
import type { RowOperationFlags, ViewMode } from "./submit";

/** 敏感级（kx_form_field.sensitivity_level，NONE/LOW/MEDIUM/HIGH，默认 NONE） */
export type SensitiveLevel = "NONE" | "LOW" | "MEDIUM" | "HIGH";

/** 字典形态（kx_dict_type.structure，创建后不可改） */
export type DictStructure = "FLAT" | "TREE";

/**
 * 字段语义角色。`deadline` 受 M05 R3 截止时间锁定约束（发起写单后全链不可编辑，
 * 唯一可编辑窗口 = START 视角写单前）；`computed` 计算字段由服务端脚本试算
 * 下发、提交时重算为权威值（D2——前端不执行脚本）。其余取值原样透传。
 */
export type SemanticRole = "normal" | "deadline" | "computed" | (string & {});

export const SEMANTIC_ROLE_DEADLINE = "deadline";
export const SEMANTIC_ROLE_COMPUTED = "computed";

/**
 * 物理类型调色板（FormFieldDef.extJson `column.type`）：11 值封闭集。仅服务端
 * 消费（表结构 DDL），前端零解释——类型面随字段定义原样透传。
 */
export const COLUMN_STORAGE_TYPES = [
  "varchar",
  "text",
  "smallint",
  "int",
  "bigint",
  "decimal",
  "boolean",
  "date",
  "timestamp",
  "timestamptz",
  "jsonb",
] as const;

export type ColumnStorageType = (typeof COLUMN_STORAGE_TYPES)[number];

/**
 * 字段级列属性（ext_json `column.*`）：nullable 显式 false = NOT NULL（缺省可空）、
 * default 为列默认值字面量、comment 为列注释。随字段定义透传，前端零解释。
 */
export interface FieldColumnConfig {
  type?: ColumnStorageType;
  nullable?: boolean;
  default?: string;
  comment?: string;
}

/**
 * 字段级业务配置（M03 校验规则 + 数据级专属配置，存 kx_form_field.ext_json）。
 * 校验规则数组间"与"组合；三个**表达式脚本**键 `validateScript` / `computeScript` /
 * `defaultValueScript` 与其它仅服务端执行的键一律经索引签名原样透传，前端不解释
 * （D2，前端零表达式引擎）。
 */
export interface FieldConfig {
  /**
   * 静态默认值：发起渲染时字段无值（undefined/null）的初值兜底，
   * 形态随 dataType；默认值脚本（defaultValueScript）由服务端求值后随 data.main
   * 下发，本键只承载静态形态（behavior.defaultValueShape 收敛）。
   */
  defaultValue?: string | number | boolean | string[];
  /** string/text 最大长度（string varchar ≤255） */
  minLength?: number;
  maxLength?: number;
  /** integer/decimal/money 数值区间 */
  min?: number;
  max?: number;
  /** decimal/money 精度（money 默认 2） */
  precision?: number;
  /** money 币种（默认 CNY） */
  currency?: string;
  /** 正则（源文本形式，前端校验仅作体验，服务端权威） */
  pattern?: string;
  /** date/datetime 可选区间 */
  minDate?: string;
  maxDate?: string;
  /** 静态选项（未绑字典的 enum/enum_multi） */
  options?: { label: string; value: string }[];
  /** attachment：文件数量 / 类型 / 大小 */
  maxCount?: number;
  maxSizeMB?: number;
  allowedExtensions?: string[];
  /** 子表行数上限 */
  maxRows?: number;
  /** 列级物理属性（ext_json column.* 子对象） */
  column?: FieldColumnConfig;
  [key: string]: unknown;
}

/** 字段定义（M03 版本快照交换格式 ∩ 渲染包 fields；子表列字段经 children 携带） */
export interface FormFieldDef {
  key: string;
  label: string;
  dataType: DataType;
  /** kx_form_widget.widget_key 弱引用（快照同时输出 dataType + widget，降级链输入） */
  widget: string;
  required?: boolean;
  readonly?: boolean;
  hidden?: boolean;
  dictKey?: string;
  /** 仅末级可选（级联字典） */
  dictLeafOnly?: boolean;
  semanticRole?: SemanticRole;
  sensitiveLevel?: SensitiveLevel;
  sort?: number;
  group?: string;
  /** 块内跨列数（1..块 columns；缺省 1 = 单列占位，渲染端按块列数收窄） */
  span?: number;
  placeholder?: string;
  fieldConfig?: FieldConfig;
  /** widget 配置项（kx_form_widget.config_schema 的实例值） */
  widgetConfig?: Record<string, unknown>;
  /** 子表列字段（subtable 类型；parent_field_key 关联，孙表经 children 递归） */
  children?: FormFieldDef[];
}

/* ---------- 节点级脱敏（M05 mask_policy）---------- */

/**
 * 节点级脱敏条目（渲染包 maskPolicy[]，与后端 MaskPolicyEntry 同名同形）：
 * fieldPath → maskRuleKey（平台级注册表引用）。命中路径的展示值由服务端按规则
 * 掩码后下发（原值不出口），提交侧同路径值一律剔除视同未修改——前端不解释
 * 规则内容，仅按路径集落只读展示与提交剔除。
 */
export interface MaskPolicyEntry {
  fieldPath: string;
  maskRuleKey: string;
}

/* ---------- widget 注册表元数据（kx_form_widget，D20） ---------- */

export type WidgetSource = "BUILTIN" | "CUSTOM" | "PLUGIN";
export type WidgetStatus = "ENABLED" | "DISABLED";

/** GET /form-meta / form-widgets 条目（M03 表列的同构转录）*/
export interface WidgetMeta {
  widgetKey: string;
  name: string;
  description?: string;
  icon?: string;
  /** 面板分组 / 组内排序 */
  category?: string;
  sortNo?: number;
  /** 兼容 dataType 集合（封闭集内） */
  dataTypes: DataType[];
  /** 作为默认组件的 dataType 集合（同一 dataType 全表至多一个，渲染降级目标） */
  defaultFor?: DataType[] | null;
  /** FLAT/TREE 限定；null/undefined = 通用条目 */
  dictStructure?: DictStructure | null;
  /** 属性面板配置 schema（JSON Schema，第三方前端同构消费） */
  configSchema?: Record<string, unknown> | null;
  /** 前端渲染器契约键（缺省 = widgetKey） */
  renderer?: string | null;
  source: WidgetSource;
  pluginId?: string | null;
  status: WidgetStatus;
}

/* ---------- 字典引用（渲染包只带键引用，项数据经字典接口运行时拉取） ---------- */

export interface DictRef {
  dictKey: string;
  structure: DictStructure;
}

export interface DictItem {
  code: string;
  label: string;
  /** 树形父码（FLAT 恒空串；根用固定哨兵空串） */
  parentCode?: string;
  status?: WidgetStatus;
  ext?: Record<string, unknown>;
}

/** 字典选项（TREE 降级渲染时 label 取全路径 "网络类 / 路由器 / 光猫故障"） */
export interface DictOption {
  code: string;
  /** 全路径标签 */
  path: string;
  leaf: boolean;
}

/* ---------- 渲染包（M05 顶层骨架转录）---------- */

export interface RenderBindingRef {
  processDefKey: string;
  processVersion: number;
  nodeKey: string;
}

export interface RenderFormRef {
  formKey: string;
  formVersion: number;
  schemaVersion: number;
}

export interface NodeContext {
  viewMode: ViewMode;
  isHandler: boolean;
  /** 节点展示字段路径集（含子表内路径，如 "invoice.items.remark"） */
  displayFields: string[];
  /** 处置人可编辑字段集（含子表内路径 `父键.子键`；非处置人为空集） */
  editableFields: string[];
  rowOperations?: Record<string, RowOperationFlags>;
  /** 仅展示参考值，以后端裁决为准 */
  availableOperations?: string[];
  comment?: { fieldKey: string; required: boolean };
}

export interface SubtableData {
  key: string;
  primaryRowId?: number | null;
  /**
   * 行 = 列键 → 值的平铺对象，行身份键 `rowId`（数值，服务端行主键——提交集
   * 语义：行携 rowId = 更新、缺省 = 新增）。草稿恢复/办理渲染的行集须原样携带
   * rowId，重提才更新原行而非复制。
   */
  rows: Record<string, unknown>[];
  children?: Record<string, { groupByParentRow?: boolean }>;
}

/**
 * 节点布局快照（binding.layout_snapshot）：字段顺序 + 卡片分组 + 栅格跨列——
 * group 携标题/栅格列数、field 携组内跨列数 span（缺省 1，超过组 columns 收窄为
 * 全宽）。未入布局的字段按 fields 定义顺序兜底渲染。
 */
export type LayoutBlock =
  | { type: "field"; key: string; span?: number }
  | { type: "group"; title?: string; columns?: number; children: LayoutBlock[] };

export type LayoutSnapshot = LayoutBlock[];

/* ---------- 内容块目录（块 = schema 一等结构单元）---------- */

/**
 * 内容块目录条目（kx_form_layout.layoutTree `blocks` 段同构）：blockKey 稳定标识
 * （节点绑定/权限的唯一粒度锚，R13-a）、title 节标题、sortNo 目录序（缺省 0，按值
 * 稳定排序）。每根级字段唯一归属一块（字段侧载体 = FormFieldDef.group ↔ wire
 * groupName）；子表容器整块随行（R13-d，容器下叶子不要求归属）。缺席 = 未分块
 * 表单，渲染结构零变化。
 */
export interface FormBlockDef {
  blockKey: string;
  title: string;
  sortNo?: number;
  /** 块栏栅格列数（1/2/3；缺省 1 = 单列直排） */
  columns?: number;
}

/** 表单结构（渲染包 form 段；快照 schema 的字段树载体） */
export interface FormDesignSchema {
  layout?: LayoutSnapshot;
  /** 内容块目录（存在且非空时块分节优先于 layout——画布组织单元）*/
  blocks?: FormBlockDef[];
  fields: FormFieldDef[];
}

/**
 * 渲染包：三视角（发起/办理/回看）同一载荷结构，视角语义由后端
 * 组装进包，渲染器不做视角特判。
 */
export interface RenderPackage {
  bindingRef: RenderBindingRef;
  formRef: RenderFormRef;
  nodeContext: NodeContext;
  form: FormDesignSchema;
  data: {
    main: Record<string, unknown>;
    subtables?: SubtableData[];
    variables?: Record<string, unknown>;
    /** COMPUTED 字段试算结果（服务端脚本下发，前端只展示，D2） */
    computed?: Record<string, unknown>;
  };
  dictRefs?: DictRef[];
  linkage?: LinkageRule[];
  /** 节点级脱敏策略：命中路径展示值已按规则掩码、提交值剔除视同未修改 */
  maskPolicy?: MaskPolicyEntry[];
}

/* ---------- 派生索引（纯函数，engine/pipeline 共用——防方向倒置收口于此） ---------- */

/** 字段路径 → dataType 索引（子表列以 `父键.子键` 入表；联动求值 dataTypes 入参） */
export function collectDataTypes(pkg: RenderPackage): Record<string, DataType> {
  const map: Record<string, DataType> = {};
  const walk = (fields: readonly FormFieldDef[], parent: string | null): void => {
    for (const field of fields) {
      const path = parent === null ? field.key : `${parent}.${field.key}`;
      map[path] = field.dataType;
      if (field.children?.length) walk(field.children, path);
    }
  };
  walk(pkg.form.fields, null);
  return map;
}

/** 渲染包引用的全部字典键（主表 + 子表列去重；dictRefs 预取输入） */
export function collectDictKeys(pkg: RenderPackage): string[] {
  const keys = new Set<string>();
  for (const field of pkg.form.fields) {
    if (field.dictKey) keys.add(field.dictKey);
    for (const child of field.children ?? []) {
      if (child.dictKey) keys.add(child.dictKey);
    }
  }
  return [...keys];
}

/** 条件模型再导出（schema 消费面单一入口；模型本体归 condition/model） */
export type { ConditionNode, LinkageRule } from "../condition/model";
/** 提交协议再导出（schema 消费面单一入口；本体归 contract/submit——防循环依赖叶子） */
export type { RowOperationFlags, SubmitPayload, SubtablePayload, ViewMode } from "./submit";
