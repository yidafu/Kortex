import type { WidgetRenderContext } from "../contract/widget-contract";

/** 开关（boolean 默认组件）：checkbox 承载两项；widgetConfig 携开/关文案 */
export function SwitchWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur, widgetConfig } = ctx;
  return (
    <input
      type="checkbox"
      checked={value === true || value === "true"}
      disabled={disabled}
      readOnly={readOnly}
      aria-label={
        widgetConfig?.onLabel !== undefined && widgetConfig?.offLabel !== undefined
          ? `${String(widgetConfig.onLabel)}/${String(widgetConfig.offLabel)}`
          : field.label
      }
      data-kx-widget="switch"
      data-kx-on={value === true || value === "true" ? "true" : "false"}
      onChange={(event) => onChange(event.currentTarget.checked)}
      onBlur={onBlur}
    />
  );
}
