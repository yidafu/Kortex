/**
 * 选择类（字典/静态选项；TREE 选项由 dict 层以全路径平铺）。
 * 文档化降级同构（D20 渲染降级链）：tree-select / cascade-select → select
 * （全路径平铺）、radio 系 → select，映射见 registry/builtin-widgets。
 */

import { Select } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { selectOptions } from "./shared";

export function SelectWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = selectOptions(ctx);
  const current = value === null || value === undefined ? "" : String(value);
  return (
    <Select
      value={current}
      disabled={disabled || readOnly}
      ariaLabel={field.label}
      data-kx-widget="select"
      placeholder={field.placeholder ?? ""}
      options={options.map((option) => ({ value: option.code, label: option.path }))}
      onChange={(next) => {
        onChange(next === "" ? null : next);
        onBlur();
      }}
      onBlur={onBlur}
    />
  );
}
