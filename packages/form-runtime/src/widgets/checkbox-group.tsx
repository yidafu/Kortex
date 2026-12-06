/** 复选组（enum_multi 平铺字典形态）：与 multi-select 同一数据层、平铺交互形态 */
import * as stylex from "@stylexjs/stylex";
import { Checkbox } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectOptions, selectedCodes, toggleInCodes } from "./shared";
import { widgetStyles } from "./widget-layout";

export function CheckboxGroupWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = selectOptions(ctx);
  const selected = selectedCodes(value);
  const selectedSet = new Set(selected);

  if (options.length === 0) {
    return <div data-kx-widget="checkbox-group">{message("formRuntime.optionsEmpty")}</div>;
  }
  return (
    <div
      role="group"
      aria-label={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="checkbox-group"
      onBlur={onBlur}
      {...stylex.props(widgetStyles.group)}
    >
      {options.map((option) => (
        <Checkbox
          key={option.code}
          checked={selectedSet.has(option.code)}
          disabled={disabled || readOnly}
          aria-label={message("formRuntime.selectOption", { value: option.path })}
          label={option.path}
          onChange={(checked) => onChange(toggleInCodes(selected, option.code, checked))}
        />
      ))}
    </div>
  );
}
