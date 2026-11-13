import type { WidgetRenderContext } from "../contract/widget-contract";
import { datetimeTextOf } from "./shared";

/** 日期时间选择（datetime 默认组件，deadline 标记承载）：datetime-local 值形态 */
export function DateTimeWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <input
      type="datetime-local"
      value={datetimeTextOf(value)}
      disabled={disabled}
      readOnly={readOnly}
      aria-label={field.label}
      data-kx-widget="datetime-picker"
      onChange={(event) => {
        const raw = event.currentTarget.value;
        onChange(raw === "" ? null : raw);
      }}
      onBlur={onBlur}
    />
  );
}
