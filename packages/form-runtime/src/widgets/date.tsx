import { Input } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { dateTextOf } from "./shared";

/** 日期选择（date 默认组件）：原生 date 控件，值形态 YYYY-MM-DD（裸日期串字面直取） */
export function DateWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <Input
      type="date"
      value={dateTextOf(value)}
      disabled={disabled}
      readOnly={readOnly}
      ariaLabel={field.label}
      data-kx-widget="date-picker"
      onChange={(raw) => {
        onChange(raw === "" ? null : raw);
      }}
      onBlur={onBlur}
    />
  );
}
