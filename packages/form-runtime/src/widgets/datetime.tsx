import { Input } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { datetimeTextOf } from "./shared";

/** 日期时间选择（datetime 默认组件，deadline 标记承载）：datetime-local 值形态 */
export function DateTimeWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <Input
      type="datetime-local"
      value={datetimeTextOf(value)}
      disabled={disabled}
      readOnly={readOnly}
      ariaLabel={field.label}
      data-kx-widget="datetime-picker"
      onChange={(raw) => {
        onChange(raw === "" ? null : raw);
      }}
      onBlur={onBlur}
    />
  );
}
