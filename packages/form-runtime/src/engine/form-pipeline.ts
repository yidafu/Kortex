/**
 * 字段渲染管线共享输入（FormBody 供给、FieldBlock 消费）：渲染包 / 表单实例 /
 * 字典与选项 / 服务端错误等跨字段输入经 Context 下发，替代三级逐层透传——
 * 分节只承担布局，FieldBlock 直连管线取用。FieldBlock 仅在 FormBody 内渲染，
 * 脱离 Provider 视为管线装配错误（fail-fast，同 widget 管线单入口口径）。
 */

import { createContext, useContext } from "react";
import type {
  FileTransferPort,
  PickerKind,
  PickerOption,
  WidgetRegistry,
} from "../contract/widget-contract";
import type { DictItem, RenderPackage } from "../contract/schema";
import type { DefaultWidgetMap } from "../registry/form-meta";
import type { KortexForm } from "./form-instance";

/** FormBody → FieldBlock 跨字段共享输入（逐键击渲染间引用稳定） */
export interface FormPipelineValue {
  pkg: RenderPackage;
  form: KortexForm;
  widgetRegistry?: WidgetRegistry;
  /** dataType 默认组件映射（form-meta 真相注入；降级链消费） */
  defaultWidgets?: DefaultWidgetMap;
  dictItems: Record<string, DictItem[]>;
  pickerOptions?: Partial<Record<PickerKind, PickerOption[]>>;
  /** 选项供给截断标记（FE-PKG-09：选项类组件空结果文案区分「无匹配/超上限」） */
  pickerSupplyTruncated?: Partial<Record<PickerKind, boolean>>;
  fileTransfer?: FileTransferPort;
  serverErrors: Record<string, string>;
  onClearError: (key: string) => void;
  /**
   * H4b 输入拦截（主表 fieldKey 粒度同步守卫，§3.7.2）：变换后落状态 / 拒绝且
   * 原值不落（DynamicForm 注入；无守卫时恒放行）。先于状态落定运行。
   */
  applyGuard: (
    key: string,
    next: unknown,
  ) => { ok: true; value: unknown } | { ok: false; error: string };
  /** 守卫拒绝文案回显通道（与 422xx setFieldErrors 同位） */
  onFieldError: (key: string, error: string) => void;
}

export const FormPipelineContext = createContext<FormPipelineValue | null>(null);

export function useFormPipeline(): FormPipelineValue {
  const value = useContext(FormPipelineContext);
  if (!value) throw new Error("FieldBlock must be rendered inside FormBody");
  return value;
}
