/**
 * widget 渲染契约（注册表与组件实现的公共依赖面）。
 *
 * 单独成模块避免 registry ↔ widgets 循环依赖：组件实现只依赖本契约
 * （WidgetRenderContext / useWidgetRuntime），不回引注册表。
 *
 * K2 口径（2026-12-06 基础组件单源裁定）：内置 widget 直接消费 @kortex/ui 基线组件
 * （C5 批的零样式 headless 形态退役），应用层仍可经叠加注册表整体替换（§3.2-1
 * E11 通道）；UploadedFileMeta 契约面随本包自带（原仓在 @kortex/ui，K2 未落）。
 */

import { createContext, useContext, type ComponentType, type ReactNode } from "react";
import type { FieldStates } from "../engine/field-states";
import type { DictItem, DictOption, FieldConfig, FormFieldDef, RowOperationFlags } from "./schema";

/** 附件条目（M11 文件契约的最小前端形态；传输经 FileTransferPort 注入） */
export interface UploadedFileMeta {
  fileKey: string;
  fileName: string;
  sizeBytes?: number;
  contentType?: string;
}

/**
 * 文件传输端口（M11 文件契约的渲染层注入点，与 dictLoader 同一注入模式）：
 * upload 的 fieldKey 由运行时按当前字段补齐，formKey/ownerBusinessKey 等
 * 上下文由应用层构造端口时绑定。未注入时附件字段按只读清单降级渲染。
 */
export interface FileTransferPort {
  upload: (file: File, context: { fieldKey: string }) => Promise<UploadedFileMeta>;
  resolveDownloadUrl: (file: UploadedFileMeta) => Promise<string>;
}

/** 选项供给条目（不透明业务键 + 展示名 + 可选层级归属；D13 单门——组件不感知主数据结构） */
export interface PickerOption {
  code: string;
  label: string;
  parentCode?: string;
}

export type PickerKind = "person" | "org" | "region";

/**
 * 选项供给端口（M11 聚合契约 /persons、/orgs、/regions 的渲染层注入点，与
 * dictLoader 同一注入模式）：应用层装配数据源，组件只消费出参选项。
 *
 * 可选 `supplyTruncated`（FE-PKG-09）：整集预取形态下供给被上限截断时按 kind 置位，
 * 渲染器记录后下发 `pickerSupplyTruncated`——选项类组件空结果文案据此区分
 * 「无匹配」与「目录超上限」，不再把截断谎报成无匹配。
 */
export interface PickerOptionsPort {
  (kind: PickerKind): Promise<PickerOption[]>;
  /** kind 的选项供给是否被截断（超出供给上限；未实现视为不截断） */
  supplyTruncated?: (kind: PickerKind) => boolean;
}

export interface WidgetRenderContext {
  field: FormFieldDef;
  config?: FieldConfig;
  value: unknown;
  disabled: boolean;
  readOnly: boolean;
  /** 当前命中错误（体验校验 / 422xx 回显），由渲染层传入 */
  error?: string;
  /** widget 配置项实例值（kx_form_widget.config_schema 的实例值，属性面板写入 field.widgetConfig） */
  widgetConfig?: Record<string, unknown>;
  /** 字典选项（渲染器按 dictKey 预取后传入；未配置 loader 时为 undefined） */
  dictOptions?: DictOption[];
  /** 当前字段字典的原始项集（tree-select / cascade-select 组层级用；平铺组件消费 dictOptions） */
  dictItems?: DictItem[];
  /** 选人/组织/区域选项（渲染器按 pickerLoader 预取后传入；未注入端口时为 undefined——组件按不透明键降级） */
  pickerOptions?: Partial<Record<PickerKind, PickerOption[]>>;
  /** 选项供给截断标记（渲染器自端口 supplyTruncated 记录；FE-PKG-09 空结果文案区分用） */
  pickerSupplyTruncated?: Partial<Record<PickerKind, boolean>>;
  /** 子表行操作开关（rowOperations[子表键]，subtable 组件消费） */
  rowOperations?: RowOperationFlags;
  /** 文件传输端口（未注入时附件字段按只读清单降级） */
  fileTransfer?: FileTransferPort;
  onChange: (value: unknown) => void;
  onBlur: () => void;
}

export type WidgetComponent = ComponentType<WidgetRenderContext>;
export type WidgetRegistry = Record<string, WidgetComponent>;

/** 子表单元格渲染入参（子字段定义 + 行内值 + `父.子` 状态查找路径） */
export interface SubtableCellProps {
  field: FormFieldDef;
  value: unknown;
  disabled: boolean;
  readOnly: boolean;
  /** 字段状态查找路径（`父键.子键`，对齐 FieldStates 键形；缺省按可编辑处理） */
  fieldPath?: string;
  onChange: (value: unknown) => void;
  onBlur: () => void;
}

/**
 * 子表单元格经渲染器提供的 renderCell 通道复用同一 widget 管线；fieldStates 供子表列
 * 消费 `父.子` 状态（U10 major-5：列级权限/隐藏/联动只读镜像）
 */
export const WidgetRuntimeContext = createContext<{
  renderCell?: (props: SubtableCellProps) => ReactNode;
  fieldStates?: FieldStates;
}>({});

export function useWidgetRuntime(): {
  renderCell?: (props: SubtableCellProps) => ReactNode;
  fieldStates?: FieldStates;
} {
  return useContext(WidgetRuntimeContext);
}
