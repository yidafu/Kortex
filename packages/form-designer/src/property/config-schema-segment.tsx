/**
 * configSchema 动态段（E13——非 11 卡之一，注册表第 12 动态挂载位；权威 =
 * 表单设计器核心设计 §2-3 configSchema 行 + §2-10-4⑫ 五步机制）：
 * ① widgetMeta.configSchema（JSON Schema 常用子集）→ ② schemaToFormFields（未识别
 * 构造跳过——服务端 ConfigSchemaSpec isObject 42240 兜底）→ ③ buildConfigPackage
 * 伪造 RenderPackage（bindingRef = designer 占位、viewMode = START、isHandler = true、
 * editableFields = configFields 全键、data.main = field.widgetConfig 现值）→
 * ④ DynamicForm 渲染（showSubmit = false、key = `${field.key}:${field.widget}` 强制
 * 重挂防串值）→ ⑤ onValuesChange 经 onChange({widgetConfig}) 上抛——stableText 指纹
 * 比对防无变更回写收口在 PropertyPanel（写通道二分 §2-10-2）。
 */

import { DynamicForm, schemaToFormFields } from "@kortex/form-runtime";
import type { FieldValues, FormFieldDef, RenderPackage } from "@kortex/form-runtime";
import type { ReactNode } from "react";
import { CardShell, type PropertyCardProps } from "./property-card";

/** configSchema → 伪造 RenderPackage（五步机制第 ③ 步——DynamicForm 渲染输入） */
export function buildConfigPackage(
  field: FormFieldDef,
  schema: Record<string, unknown> | null | undefined,
): RenderPackage {
  const configFields = schemaToFormFields(schema);
  return {
    bindingRef: { processDefKey: "designer", processVersion: 0, nodeKey: "property-panel" },
    formRef: { formKey: "widget-config", formVersion: 0, schemaVersion: 0 },
    nodeContext: {
      viewMode: "START",
      isHandler: true,
      displayFields: [],
      editableFields: configFields.map((configField) => configField.key),
    },
    form: { fields: configFields },
    data: { main: { ...(field.widgetConfig ?? {}) } },
  };
}

/** 组件配置卡（注册表 aspect = "config"；widget 声明 configSchema 时挂载） */
export function ConfigSchemaSegment({ field, context, onChange }: PropertyCardProps): ReactNode {
  const widgetMeta = context.widgets.find((item) => item.widgetKey === field.widget);
  const schema = widgetMeta?.configSchema ?? null;
  if (schema === null) return null;
  const handleValuesChange = (values: FieldValues): void => {
    // widgetConfig 整对象替换通道（写通道二分第二通道）——指纹比对在 panel applyPatch
    onChange({ widgetConfig: values as Record<string, unknown> });
  };
  const configCount = Object.keys(field.widgetConfig ?? {}).length;
  return (
    <CardShell
      title="组件配置"
      sectionKey="config"
      summary={configCount > 0 ? `${configCount} 项` : "未配置"}
    >
      {/* key = `${field.key}:${field.widget}` 强制重挂：换字段 / 换组件时 DynamicForm
          整体重置，防上一字段的配置值串入（§2-10-4⑫ 第 ④ 步） */}
      <DynamicForm
        key={`${field.key}:${field.widget}`}
        pkg={buildConfigPackage(field, schema)}
        showSubmit={false}
        onValuesChange={handleValuesChange}
      />
    </CardShell>
  );
}
