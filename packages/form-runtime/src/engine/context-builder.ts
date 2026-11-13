/**
 * WidgetRenderContext 唯一组装点（§3.2-4 Builder）。
 *
 * 原仓 16 字段 ctx 在 field-block 与 form-body 手工拼两份（新增强字段需同步 5 处），
 * 收口为单组装函数：主表通道与子表 renderCell 通道参数化，组件实现只消费契约类型。
 */

import type {
  FileTransferPort,
  PickerKind,
  PickerOption,
  WidgetRenderContext,
} from "../contract/widget-contract";
import type { DictItem, FormFieldDef, RenderPackage } from "../contract/schema";
import { optionsForField } from "./render-package";

export interface WidgetContextInputs {
  pkg: RenderPackage;
  field: FormFieldDef;
  value: unknown;
  /** 字段状态（editable 之外一律锁定） */
  state: "editable" | "readonly" | "hidden";
  dictItems: Record<string, DictItem[]>;
  pickerOptions?: Partial<Record<PickerKind, PickerOption[]>>;
  pickerSupplyTruncated?: Partial<Record<PickerKind, boolean>>;
  fileTransfer?: FileTransferPort;
  error?: string;
  onChange: (value: unknown) => void;
  onBlur: () => void;
}

/**
 * 组装 WidgetRenderContext（主表与子表单元格共用）：disabled/readOnly 由 state
 * 派生、字典/选项/端口按渲染器预取面下发、子表行操作开关仅子表字段携带。
 */
export function buildWidgetContext(inputs: WidgetContextInputs): WidgetRenderContext {
  const { pkg, field, value, state, dictItems, pickerOptions, pickerSupplyTruncated } = inputs;
  const editable = state === "editable";
  return {
    field,
    config: field.fieldConfig,
    widgetConfig: field.widgetConfig,
    value,
    disabled: !editable,
    readOnly: !editable,
    error: inputs.error,
    dictOptions: optionsForField(pkg, field, dictItems),
    dictItems: field.dictKey ? dictItems[field.dictKey] : undefined,
    pickerOptions,
    pickerSupplyTruncated,
    rowOperations: pkg.nodeContext.rowOperations?.[field.key],
    fileTransfer: inputs.fileTransfer,
    onChange: inputs.onChange,
    onBlur: inputs.onBlur,
  };
}

/** 子表单元格通道入参（renderCell 消费；fieldPath = `父.子` 状态查找路径） */
export interface SubtableCellInputs {
  pkg: RenderPackage;
  field: FormFieldDef;
  value: unknown;
  fieldPath: string;
  states: Record<string, "editable" | "readonly" | "hidden">;
  /** 行级禁用/只读（行操作开关与父字段状态已并入；与列状态取或——任一锁定即锁定） */
  disabled: boolean;
  readOnly: boolean;
  dictItems: Record<string, DictItem[]>;
  pickerOptions?: Partial<Record<PickerKind, PickerOption[]>>;
  pickerSupplyTruncated?: Partial<Record<PickerKind, boolean>>;
  fileTransfer?: FileTransferPort;
  onChange: (value: unknown) => void;
  onBlur: () => void;
}

/** 子表单元格 ctx 组装：列状态按 `父.子` 路径查（缺省按可编辑处理——对齐原 renderCell 口径） */
export function buildSubtableCellContext(inputs: SubtableCellInputs): WidgetRenderContext {
  const ctx = buildWidgetContext({
    pkg: inputs.pkg,
    field: inputs.field,
    value: inputs.value,
    state: inputs.states[inputs.fieldPath] ?? "editable",
    dictItems: inputs.dictItems,
    pickerOptions: inputs.pickerOptions,
    pickerSupplyTruncated: inputs.pickerSupplyTruncated,
    fileTransfer: inputs.fileTransfer,
    onChange: inputs.onChange,
    onBlur: inputs.onBlur,
  });
  return {
    ...ctx,
    disabled: ctx.disabled || inputs.disabled,
    readOnly: ctx.readOnly || inputs.readOnly,
  };
}
