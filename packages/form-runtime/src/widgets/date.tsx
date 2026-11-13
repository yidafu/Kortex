import type { WidgetRenderContext } from "../contract/widget-contract";
import { dateTextOf } from "./shared";

/** 日期选择（date 默认组件）：原生 date 控件，值形态 YYYY-MM-DD（裸日期串字面直取） */
export function DateWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <input
      type="date"
      value={dateTextOf(value)}
      disabled={disabled}
      readOnly={readOnly}
      aria-label={field.label}
      data-kx-widget="date-picker"
      onChange={(event) => {
        const raw = event.currentTarget.value;
        onChange(raw === "" ? null : raw);
      }}
      onBlur={onBlur}
    />
  );
}
