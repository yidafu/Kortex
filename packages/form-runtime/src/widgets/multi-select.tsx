/**
 * 多选下拉（enum_multi 默认组件）：checkbox 清单承载（原 Popover 交互归应用层经叠加
 * 注册表覆盖）；与 checkbox-group（平铺复选形态）同一数据层、不同交互形态。
 */

import * as stylex from "@stylexjs/stylex";
import { Checkbox } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectOptions, selectedCodes, toggleInCodes } from "./shared";
import { widgetStyles } from "./widget-layout";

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
      {...stylex.props(widgetStyles.group)}
    >
      {options.map((option) => (
        <Checkbox
          key={option.code}
          checked={selectedSet.has(option.code)}
          disabled={disabled || readOnly}
          aria-label={message("formRuntime.selectOption", { value: option.path })}
          label={option.path}
          onChange={(checked) => toggle(option.code, checked)}
        />
      ))}
    </div>
  );
}
