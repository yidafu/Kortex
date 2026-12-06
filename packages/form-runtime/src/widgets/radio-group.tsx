/** 单选组（静态小选项平铺形态；string/boolean/enum × FLAT） */
import { RadioGroup } from "@kortex/ui";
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
    <RadioGroup
      ariaLabel={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="radio-group"
      name={field.key}
      disabled={disabled || readOnly}
      value={current === "" ? null : current}
      options={options.map((option) => ({ value: option.code, label: option.path }))}
      onChange={(next) => onChange(next)}
      onBlur={onBlur}
    />
  );
}
