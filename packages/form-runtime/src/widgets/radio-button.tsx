/** 按钮单选组（enum 平铺字典形态；不识别时按 select 降级——降级链见 registry） */
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectOptions } from "./shared";

export function RadioButtonWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = selectOptions(ctx);
  const current = value === null || value === undefined ? "" : String(value);

  if (options.length === 0) {
    return <div data-kx-widget="radio-button">{message("formRuntime.optionsEmpty")}</div>;
  }
  return (
    <div
      role="radiogroup"
      aria-label={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="radio-button"
      onBlur={onBlur}
    >
      {options.map((option) => (
        <button
          key={option.code}
          type="button"
          role="radio"
          aria-checked={current === option.code}
          disabled={disabled || readOnly}
          onClick={() => onChange(option.code)}
        >
          {option.path}
        </button>
      ))}
    </div>
  );
}
