/**
 * 级联选择（enum × TREE 多级 select 联动）：逐级下拉——选中上级展开其子级，
 * 末级选中落值。值 = 末级 code（列值单码）。
 */

import * as stylex from "@stylexjs/stylex";
import { Select } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { buildOptionTree, findNode, ancestorPathOf } from "../dict/option-tree";
import { widgetStyles } from "./widget-layout";

export function CascadeSelectWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options =
    ctx.dictItems?.map((item) => ({
      code: item.code,
      label: item.label,
      parentCode: item.parentCode,
    })) ?? (ctx.dictOptions ?? []).map((option) => ({ code: option.code, label: option.path }));
  const roots = buildOptionTree(options);
  const current = value === null || value === undefined ? "" : String(value);

  // 已选末级 → 祖先链逐级路径；未选时首级 = 根集
  const trail = ancestorPathOf(roots, current);
  const trailCodes = trail.map((node) => node.code);
  const levels: { nodes: { code: string; label: string }[]; selected: string }[] = [];
  let frontier: { code: string; label: string; children?: unknown }[] = roots;
  let level = 0;
  while (frontier.length > 0) {
    const selectedCode = trailCodes[level] ?? "";
    levels.push({
      nodes: frontier.map((node) => ({ code: node.code, label: node.label })),
      selected: selectedCode,
    });
    const next =
      selectedCode === ""
        ? []
        : ((findNode(roots, selectedCode)?.children as typeof frontier | undefined) ?? []);
    if (next.length === 0) break;
    frontier = next;
    level += 1;
  }

  return (
    <div
      role="group"
      aria-label={message("formRuntime.optionsGroupAria", { label: field.label })}
      data-kx-widget="cascade-select"
      onBlur={onBlur}
      {...stylex.props(widgetStyles.cascade)}
    >
      {levels.map((entry, index) => (
        <Select
          key={index}
          value={entry.selected}
          disabled={disabled || readOnly}
          ariaLabel={message("formRuntime.cascadeLevelAria", {
            label: field.label,
            level: index + 1,
          })}
          placeholder=""
          width="auto"
          style={{ flex: "1 1 140px", minWidth: 0 }}
          options={entry.nodes.map((node) => ({ value: node.code, label: node.label }))}
          onChange={(code) => {
            // 选非末级 = 展开路径不落值（值仍为末级选中）；选末级 = 落值
            const node = code === "" ? undefined : findNode(roots, code);
            onChange(code === "" || node === undefined ? null : code);
          }}
        />
      ))}
    </div>
  );
}
