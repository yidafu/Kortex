/**
 * 树形选择面板（tree-select / multi-tree-select / org-picker / region-cascader 共用
 * 渲染内核）：缩进层级 + 展开折叠 + 单选/多选；leafOnly=true 时非叶子
 * 节点仅作展开路径不可选中（级联字典"默认仅限末级可选"，M03 §2.3 规则 5）。
 * 行项 = @kortex/ui ListRow（缩进 / 选中态 / 焦点环由 ui 承载）。
 *
 * ARIA（FE-PKG-03）：单选 = tree/treeitem（aria-selected/aria-expanded，行 div 以
 * role="none" 透传）；多选 = group + 复选框（选中态由 checked 承载）。
 */

import * as stylex from "@stylexjs/stylex";
import { Checkbox, ListRow } from "@kortex/ui";
import { useState, type ReactNode } from "react";
import type { PickerOption } from "../contract/widget-contract";
import { message } from "../messages";
import { buildOptionTree, flattenTree, type OptionNode } from "../dict/option-tree";
import { toggleInCodes } from "./shared";
import { widgetStyles } from "./widget-layout";

export interface TreePanelProps {
  options: readonly PickerOption[];
  multiple: boolean;
  /** 非叶子节点是否可选（tree-select "任意层级可选" = true；缺省仅叶子可选） */
  allowNonLeaf?: boolean;
  selected: readonly string[];
  onToggle: (code: string, checked: boolean) => void;
  disabled?: boolean;
  readOnly?: boolean;
}

export function TreePanel({
  options,
  multiple,
  allowNonLeaf = false,
  selected,
  onToggle,
  disabled,
  readOnly,
}: TreePanelProps): ReactNode {
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set());
  const roots = buildOptionTree(options);
  const rows = flattenTree(roots, expanded);
  const selectedSet = new Set(selected);

  const toggleExpand = (node: OptionNode) => {
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(node.code)) next.delete(node.code);
      else next.add(node.code);
      return next;
    });
  };

  const pick = (node: OptionNode) => {
    const selectable = allowNonLeaf || node.children.length === 0;
    if (!selectable) {
      toggleExpand(node);
      return;
    }
    onToggle(node.code, !selectedSet.has(node.code));
  };

  if (rows.length === 0) {
    return <div data-kx-empty="options">{message("formRuntime.optionsEmpty")}</div>;
  }

  return (
    // 单选 = ARIA tree（treeitem 承载 aria-selected/aria-expanded，行为 presentation 行）；
    // 多选 = group + 复选框（选中态由 checked 承载）
    <div
      role={multiple ? "group" : "tree"}
      data-kx-tree-panel=""
      {...stylex.props(widgetStyles.group)}
    >
      {rows.map(({ node, depth }) => {
        const isLeaf = node.children.length === 0;
        const expandable = !isLeaf;
        const selectable = allowNonLeaf || isLeaf;
        const checked = selectedSet.has(node.code);
        const label = (
          <ListRow
            depth={depth}
            selected={!multiple && checked}
            disabled={disabled || readOnly}
            style={multiple ? { flex: 1, minWidth: 0 } : undefined}
            {...(multiple
              ? expandable
                ? { "aria-expanded": expanded.has(node.code) }
                : {}
              : {
                  role: "treeitem",
                  "aria-selected": checked,
                  ...(expandable ? { "aria-expanded": expanded.has(node.code) } : {}),
                })}
            onClick={(event) => {
              // 点箭头 = 仅展开/折叠
              if (event.target instanceof Element && event.target.hasAttribute("data-tree-caret")) {
                event.preventDefault();
                toggleExpand(node);
                return;
              }
              pick(node);
            }}
            onKeyDown={(event) => {
              // 键盘展开/折叠（WAI-ARIA tree 模式方向键子集）
              if (!expandable) return;
              if (event.key === "ArrowRight" && !expanded.has(node.code)) {
                event.preventDefault();
                toggleExpand(node);
              } else if (event.key === "ArrowLeft" && expanded.has(node.code)) {
                event.preventDefault();
                toggleExpand(node);
              }
            }}
          >
            {expandable ? (
              <span aria-hidden="true" data-tree-caret="">
                {expanded.has(node.code) ? "▾" : "▸"}
              </span>
            ) : null}
            <span>{node.label}</span>
          </ListRow>
        );
        return (
          <div
            key={node.code}
            role={multiple ? undefined : "none"}
            {...stylex.props(widgetStyles.treeRow)}
          >
            {multiple && selectable ? (
              <>
                <Checkbox
                  aria-label={message("formRuntime.selectOption", { value: node.label })}
                  checked={checked}
                  disabled={disabled || readOnly}
                  onChange={(next) => onToggle(node.code, next)}
                />
                {label}
              </>
            ) : (
              label
            )}
          </div>
        );
      })}
    </div>
  );
}

export { toggleInCodes };
