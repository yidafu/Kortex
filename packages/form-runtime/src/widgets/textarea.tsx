import { Textarea } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { valueToText } from "./shared";

export function TextareaWidget(ctx: WidgetRenderContext) {
  const { field, config, value, disabled, readOnly, onChange, onBlur, widgetConfig } = ctx;
  const rows = typeof widgetConfig?.rows === "number" ? widgetConfig.rows : 3;
  return (
    <Textarea
      rows={rows}
      value={valueToText(value)}
      disabled={disabled}
      readOnly={readOnly}
      placeholder={field.placeholder}
      maxLength={config?.maxLength}
      ariaLabel={field.label}
      data-kx-widget="textarea"
      onChange={onChange}
      onBlur={onBlur}
    />
  );
}
