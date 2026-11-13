/**
 * 区域级联（region 默认组件，行政区划级联·区划码）：pickerOptions.region 供给
 * 级联下拉；端口未注入时按区划码直填降级（D13 单门）。
 */

import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { buildOptionTree, findNode, ancestorPathOf } from "../dict/option-tree";
import { OpaqueKeyInput } from "./opaque-key";

export function RegionCascaderWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const options = ctx.pickerOptions?.region;
  if (!options) return <OpaqueKeyInput {...ctx} />;

  const roots = buildOptionTree(options);
  const current = value === null || value === undefined ? "" : String(value);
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
      data-kx-widget="region-cascader"
      onBlur={onBlur}
    >
      {levels.map((entry, index) => (
        <select
          key={index}
          value={entry.selected}
          disabled={disabled || readOnly}
          aria-label={message("formRuntime.cascadeLevelAria", {
            label: field.label,
            level: index + 1,
          })}
          onChange={(event) => {
            const code = event.currentTarget.value;
            const node = code === "" ? undefined : findNode(roots, code);
            onChange(node === undefined ? null : code);
          }}
        >
          <option value="" />
          {entry.nodes.map((node) => (
            <option key={node.code} value={node.code}>
              {node.label}
            </option>
          ))}
        </select>
      ))}
    </div>
  );
}
