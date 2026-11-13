/** 复选组（enum_multi 平铺字典形态）：与 multi-select 同一数据层、平铺交互形态 */
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectOptions, selectedCodes, toggleInCodes } from "./shared";

export function CheckboxGroupWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = selectOptions(ctx);
  const selected = selectedCodes(value);
  const selectedSet = new Set(selected);

  if (options.length === 0) {
    return <div data-kx-widget="checkbox-group">{message("formRuntime.optionsEmpty")}</div>;
  }
  return (
    <fieldset
      aria-label={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="checkbox-group"
      disabled={disabled || readOnly}
      onBlur={onBlur}
    >
      {options.map((option) => (
        <label key={option.code}>
          <input
            type="checkbox"
            checked={selectedSet.has(option.code)}
            aria-label={message("formRuntime.selectOption", { value: option.path })}
            onChange={(event) =>
              onChange(toggleInCodes(selected, option.code, event.currentTarget.checked))
            }
          />
          <span>{option.path}</span>
        </label>
      ))}
    </fieldset>
  );
}
