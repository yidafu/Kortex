/** 树形多选（enum_multi × 级联字典 TREE）：TreePanel 内核多选形态 */
import type { WidgetRenderContext } from "../contract/widget-contract";
import { selectedCodes, toggleInCodes } from "./shared";
import { TreePanel } from "./tree-panel";

export function MultiTreeSelectWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options =
    ctx.dictItems?.map((item) => ({
      code: item.code,
      label: item.label,
      parentCode: item.parentCode,
    })) ?? (ctx.dictOptions ?? []).map((option) => ({ code: option.code, label: option.path }));
  const selected = selectedCodes(value);

  return (
    <div data-kx-widget="multi-tree-select" onBlur={onBlur}>
      <TreePanel
        options={options}
        multiple
        allowNonLeaf={field.dictLeafOnly !== true}
        selected={selected}
        onToggle={(code, checked) => onChange(toggleInCodes(selected, code, checked))}
        disabled={disabled}
        readOnly={readOnly}
      />
    </div>
  );
}
