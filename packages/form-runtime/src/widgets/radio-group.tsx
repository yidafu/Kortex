/** 单选组（静态小选项平铺形态；string/boolean/enum × FLAT） */
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectOptions } from "./shared";

export function RadioGroupWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = selectOptions(ctx);
  const current = value === null || value === undefined ? "" : String(value);

  if (options.length === 0) {
    return <div data-kx-widget="radio-group">{message("formRuntime.optionsEmpty")}</div>;
  }
  return (
    <fieldset
      aria-label={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="radio-group"
      disabled={disabled || readOnly}
      onBlur={onBlur}
    >
      {options.map((option) => (
        <label key={option.code}>
          <input
            type="radio"
            name={field.key}
            value={option.code}
            checked={current === option.code}
            aria-label={message("formRuntime.selectOption", { value: option.path })}
            onChange={() => onChange(option.code)}
          />
          <span>{option.path}</span>
        </label>
      ))}
    </fieldset>
  );
}
