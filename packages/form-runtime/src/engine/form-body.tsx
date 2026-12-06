/**
 * 字段渲染（DynamicForm 内部管线，DynamicForm 消费）：FormBody 按 layout 分节
 * 渲染字段块（values 订阅内渲染，联动随值重算）。分节 / 栅格跨列 = @kortex/ui
 * FormSection / FormSectionItem（列数与跨列由 data-columns / data-kx-span 承载，栅格在
 * ui 落定——2026-12-06 基础组件单源裁定）；跨字段共享输入经 FormPipelineContext 下发，
 * SectionBlock 只承担分节结构，单字段块拆见 field-block。
 */

import { FormSection, FormSectionItem } from "@kortex/ui";
import { useCallback, useEffect, useMemo, type ReactNode } from "react";
import { evaluateLinkage, type FieldValues, type LinkageEffects } from "../condition/evaluate";
import { collectDataTypes } from "./render-package";
import {
  computeFieldStates,
  expandBlockSections,
  expandLayout,
  type FieldStates,
  type LayoutSection,
} from "./field-states";
import { buildSubtableCellContext } from "./context-builder";
import type {
  FileTransferPort,
  PickerKind,
  PickerOption,
  SubtableCellProps,
  WidgetRegistry,
} from "../contract/widget-contract";
import { WidgetRuntimeContext } from "../contract/widget-contract";
import type { DictItem, FormFieldDef, RenderPackage } from "../contract/schema";
import type { DefaultWidgetMap } from "../registry/form-meta";
import { resolveWidget } from "../registry/widget-registry";
import type { KortexForm } from "./form-instance";
import { FormPipelineContext, type FormPipelineValue } from "./form-pipeline";
import { FieldBlock } from "./field-block";

/* ---------- 表单体（values 订阅内渲染，联动随值重算） ---------- */

interface FormBodyProps {
  pkg: RenderPackage;
  form: KortexForm;
  values: FieldValues;
  widgetRegistry?: WidgetRegistry;
  defaultWidgets?: DefaultWidgetMap;
  dictItems: Record<string, DictItem[]>;
  pickerOptions?: Partial<Record<PickerKind, PickerOption[]>>;
  /** 选项供给截断标记（FE-PKG-09：选项类组件空结果文案区分「无匹配/超上限」） */
  pickerSupplyTruncated?: Partial<Record<PickerKind, boolean>>;
  fileTransfer?: FileTransferPort;
  serverErrors: Record<string, string>;
  onValuesChange?: (values: FieldValues) => void;
  onClearError: (key: string) => void;
  /** H4b 输入拦截（DynamicForm 注入；无守卫时恒放行） */
  applyGuard: (
    key: string,
    next: unknown,
  ) => { ok: true; value: unknown } | { ok: false; error: string };
  /** 守卫拒绝文案回显通道 */
  onFieldError: (key: string, error: string) => void;
}

export function FormBody({
  pkg,
  form,
  values,
  widgetRegistry,
  defaultWidgets,
  dictItems,
  pickerOptions,
  pickerSupplyTruncated,
  fileTransfer,
  serverErrors,
  onValuesChange,
  onClearError,
  applyGuard,
  onFieldError,
}: FormBodyProps) {
  const dataTypes = useMemo(() => collectDataTypes(pkg), [pkg]);
  const effects = useMemo(
    () => evaluateLinkage(pkg.linkage, values, dataTypes),
    [pkg, values, dataTypes],
  );
  const states = useMemo(() => computeFieldStates(pkg, effects), [pkg, effects]);
  // 分节序：块目录存在时按块分节（R13 §4.14.1——画布组织单元优先），否则按布局快照
  // 展开（未分块表单渲染结构零变化）
  const sections = useMemo(() => expandBlockSections(pkg) ?? expandLayout(pkg), [pkg]);
  const fieldMap = useMemo(
    () => new Map(pkg.form.fields.map((field) => [field.key, field])),
    [pkg],
  );

  useEffect(() => {
    onValuesChange?.(values);
  }, [values, onValuesChange]);

  // renderCell 与 Provider value 稳定化：FormBody 在 values 订阅内渲染（每键击重渲染），
  // 引用不稳定的 renderCell/ctx 会让 context 消费方（子表单元格等）跟着全量重渲染。
  // 依赖仅取 renderCell 闭包真正消费的跨渲染输入（states 随联动/权限重算——子表单元格
  // 消费 `父.子` 状态，U10 major-5）。
  const renderCell = useCallback(
    ({
      field,
      value,
      disabled,
      readOnly,
      fieldPath,
      onChange,
      onBlur,
    }: SubtableCellProps): ReactNode => {
      // 列级权限/联动状态镜像（editableFields/rowOperations/hide·disable 均以
      // `父.子` 路径入 states）：hidden 不渲染、readonly 落只读
      const state = fieldPath !== undefined ? (states[fieldPath] ?? "editable") : "editable";
      if (state === "hidden") return null;
      const cellEditable = state === "editable";
      const resolution = resolveWidget({
        widget: field.widget,
        dataType: field.dataType,
        registry: widgetRegistry,
        defaultWidgets,
      });
      const Cell = resolution.component;
      const ctx = buildSubtableCellContext({
        pkg,
        field,
        value,
        fieldPath: fieldPath ?? field.key,
        states,
        disabled: disabled || !cellEditable,
        readOnly: readOnly || !cellEditable,
        dictItems,
        pickerOptions,
        pickerSupplyTruncated,
        fileTransfer,
        onChange,
        onBlur,
      });
      return <Cell {...ctx} />;
    },
    [
      widgetRegistry,
      defaultWidgets,
      pkg,
      dictItems,
      pickerOptions,
      pickerSupplyTruncated,
      fileTransfer,
      states,
    ],
  );
  const widgetRuntime = useMemo(() => ({ renderCell, fieldStates: states }), [renderCell, states]);
  const pipeline = useMemo<FormPipelineValue>(
    () => ({
      pkg,
      form,
      widgetRegistry,
      defaultWidgets,
      dictItems,
      pickerOptions,
      pickerSupplyTruncated,
      fileTransfer,
      serverErrors,
      onClearError,
      applyGuard,
      onFieldError,
    }),
    [
      pkg,
      form,
      widgetRegistry,
      defaultWidgets,
      dictItems,
      pickerOptions,
      pickerSupplyTruncated,
      fileTransfer,
      serverErrors,
      onClearError,
      applyGuard,
      onFieldError,
    ],
  );

  return (
    <WidgetRuntimeContext.Provider value={widgetRuntime}>
      <FormPipelineContext.Provider value={pipeline}>
        {sections.map((section, index) => (
          <SectionBlock
            // 分节为 pkg 派生的静态只读结构（useMemo 锚定，运行期不重排/过滤、无输入态），
            // LayoutSection 无稳定业务键，index 键安全
            key={index}
            section={section}
            states={states}
            effects={effects}
            fieldMap={fieldMap}
          />
        ))}
      </FormPipelineContext.Provider>
    </WidgetRuntimeContext.Provider>
  );
}

/* ---------- 单分节（结构承载；栅格跨列以 data 属性下发，无栅格 = 字段直排） ---------- */

interface SectionBlockProps {
  section: LayoutSection;
  states: FieldStates;
  effects: LinkageEffects;
  fieldMap: Map<string, FormFieldDef>;
}

function SectionBlock({ section, states, effects, fieldMap }: SectionBlockProps) {
  const rendered = section.items.flatMap(({ key, span }) => {
    const field = fieldMap.get(key);
    if (!field) return [];
    const state = states[key] ?? "readonly";
    if (state === "hidden") return [];
    const block = <FieldBlock key={key} field={field} state={state} effects={effects} />;
    // 跨列信息经 FormSectionItem 承载（收窄到组列数；缺省 1）
    const effectiveSpan =
      section.columns !== undefined && section.columns > 1
        ? Math.min(Math.max(span ?? 1, 1), section.columns)
        : undefined;
    return [
      effectiveSpan !== undefined ? (
        <FormSectionItem key={key} span={effectiveSpan}>
          {block}
        </FormSectionItem>
      ) : (
        block
      ),
    ];
  });
  if (rendered.length === 0) return null;
  return (
    <FormSection
      title={section.title}
      columns={section.columns ?? 1}
      warning={section.warning === true}
    >
      {rendered}
    </FormSection>
  );
}
