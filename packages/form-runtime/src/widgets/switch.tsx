import { Switch } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";

/** 开关（boolean 默认组件）：Switch 承载两项；widgetConfig 携开/关文案 */
export function SwitchWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, onChange, onBlur, widgetConfig } = ctx;
  const on = value === true || value === "true";
  return (
    <Switch
      checked={on}
      disabled={disabled}
      ariaLabel={
        widgetConfig?.onLabel !== undefined && widgetConfig?.offLabel !== undefined
          ? `${String(widgetConfig.onLabel)}/${String(widgetConfig.offLabel)}`
          : field.label
      }
      data-kx-widget="switch"
      data-kx-on={on ? "true" : "false"}
      onChange={onChange}
      onBlur={onBlur}
    />
  );
}
