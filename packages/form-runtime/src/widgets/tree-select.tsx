/**
 * 树形选择（enum × 级联字典 TREE 精确默认组件）：TreePanel 内核 + 已选回显。
 * dictLeafOnly 缺省语义 = 仅叶子可选（级联字典默认）。
 */

import * as stylex from "@stylexjs/stylex";
import { Input } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { displayLabelOf } from "./shared";
import { TreePanel } from "./tree-panel";
import { widgetStyles } from "./widget-layout";

export function TreeSelectWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  // 面板选项：字典原始项优先（保层级）；无字典项时平铺选项组树（孤儿提升为根）
  const options =
    ctx.dictItems?.map((item) => ({
      code: item.code,
      label: item.label,
      parentCode: item.parentCode,
    })) ?? (ctx.dictOptions ?? []).map((option) => ({ code: option.code, label: option.path }));
  const current = value === null || value === undefined ? "" : String(value);

  return (
    <div data-kx-widget="tree-select" onBlur={onBlur} {...stylex.props(widgetStyles.column)}>
      <Input
        readOnly
        ariaLabel={field.label}
        value={displayLabelOf(options, current) ?? current}
        data-kx-selected=""
      />
      <TreePanel
        options={options}
        multiple={false}
        allowNonLeaf={field.dictLeafOnly !== true}
        selected={current === "" ? [] : [current]}
        onToggle={(code, checked) => onChange(checked ? code : null)}
        disabled={disabled}
        readOnly={readOnly}
      />
    </div>
  );
}
