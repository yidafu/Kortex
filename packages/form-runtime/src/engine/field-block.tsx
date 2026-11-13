/**
 * 字段块（DynamicForm 内部管线，form-body 消费）：FieldBlock 承担单字段的
 * widget 解析、错误回显与降级提示。headless 结构（label + widget + 错误/提示行，
 * 零视觉样式）。跨字段共享输入取自 FormPipeline（form-pipeline.ts，FormBody 供给），
 * 逐字段差异（字段定义/渲染态/联动效果）走 props。
 */

import { validateFieldFormat } from "../behavior/data-type-behavior";
import type { LinkageEffects } from "../condition/evaluate";
import { maskPathsOf } from "../contract/mask";
import type { FormFieldDef } from "../contract/schema";
import { message } from "../messages";
import { resolveWidget } from "../registry/widget-registry";
import { isFieldRequired, type FieldRenderState } from "./field-states";
import { buildWidgetContext } from "./context-builder";
import { useFormPipeline } from "./form-pipeline";

interface FieldBlockProps {
  field: FormFieldDef;
  state: FieldRenderState;
  effects: LinkageEffects;
}

export function FieldBlock({ field, state, effects }: FieldBlockProps) {
  const {
    pkg,
    form,
    dictItems,
    pickerOptions,
    pickerSupplyTruncated,
    widgetRegistry,
    defaultWidgets,
    fileTransfer,
    serverErrors,
    onClearError,
    applyGuard,
    onFieldError,
  } = useFormPipeline();
  const required = isFieldRequired(field, state, effects);
  const editable = state === "editable";
  // 节点级掩码字段（M05 §4.5）：状态机已落只读，提示展示值已按规则脱敏
  const masked = maskPathsOf(pkg).has(field.key);
  const resolution = resolveWidget({
    widget: field.widget,
    dataType: field.dataType,
    registry: widgetRegistry,
    defaultWidgets,
  });
  const Widget = resolution.component;

  return (
    <form.Field name={field.key} key={field.key}>
      {(fieldApi) => {
        const value = fieldApi.state.value;
        const localError = editable ? validateFieldFormat(field, value) : null;
        const error = serverErrors[field.key] ?? localError ?? undefined;
        const widgetCtx = buildWidgetContext({
          pkg,
          field,
          value,
          state,
          dictItems,
          pickerOptions,
          pickerSupplyTruncated,
          fileTransfer,
          error,
          onChange: (next) => {
            // H4b 输入拦截：守卫先于状态落定运行——拒绝则原值不落 + 字段级错误回显
            const verdict = applyGuard(field.key, next);
            if (!verdict.ok) {
              onFieldError(field.key, verdict.error);
              return;
            }
            fieldApi.handleChange(verdict.value);
            onClearError(field.key);
          },
          onBlur: () => fieldApi.handleBlur(),
        });
        return (
          <div data-kx-field={field.key} data-kx-state={state}>
            <label>
              {field.label}
              {required && (
                <span aria-hidden="true" data-kx-required="">
                  *
                </span>
              )}
            </label>
            <Widget {...widgetCtx} />
            {masked && <div data-kx-hint="masked">{message("formRuntime.maskedHint")}</div>}
            {resolution.degraded && (
              <div data-kx-hint="degraded">
                {message("formRuntime.widgetDegraded", {
                  widget: field.widget,
                  fallback: resolution.widgetKey,
                })}
              </div>
            )}
            {error && (
              <div role="alert" data-kx-error={field.key}>
                {error}
              </div>
            )}
          </div>
        );
      }}
    </form.Field>
  );
}
