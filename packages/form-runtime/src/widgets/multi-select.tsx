/**
 * 多选下拉（enum_multi 默认组件）：checkbox 清单承载（headless 形态——原 Popover
 * 交互归应用层视觉组件）；与 checkbox-group（平铺复选形态）同一数据层、不同交互形态。
 */

import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectOptions, selectedCodes, toggleInCodes } from "./shared";

export function MultiSelectWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = selectOptions(ctx);
  const selected = selectedCodes(value);
  const selectedSet = new Set(selected);
  const toggle = (code: string, checked: boolean) => {
    onChange(toggleInCodes(selected, code, checked));
    onBlur();
  };

  if (options.length === 0) {
    return <div data-kx-widget="multi-select">{message("formRuntime.optionsEmpty")}</div>;
  }
  return (
    <div
      role="group"
      aria-label={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="multi-select"
    >
      {options.map((option) => (
        <label key={option.code}>
          <input
            type="checkbox"
            checked={selectedSet.has(option.code)}
            disabled={disabled || readOnly}
            aria-label={message("formRuntime.selectOption", { value: option.path })}
            onChange={(event) => toggle(option.code, event.currentTarget.checked)}
          />
          <span>{option.path}</span>
        </label>
      ))}
    </div>
  );
}
