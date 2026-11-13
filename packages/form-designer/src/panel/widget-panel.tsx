/**
 * 组件面板（FE §9.1 / D20 / FD1 增量；原仓 widget-panel.tsx 143 行承接）：面板数据源 =
 * form-meta 注册表（kx_form_widget——BUILTIN/CUSTOM/PLUGIN 三来源随能力清单出现），
 * category 分组 + sortNo 组内排序 + 2 列网格 + 点击添加（以该 widget 兼容首个 dataType
 * 新增字段——onAddWidget 回传元数据，apps 层 createField 编排）+ 搜索框（FD1 增量：
 * 名称 / widgetKey 包含匹配，空注册表与无命中共用空态位）。挂载位 §7-12（工作台画布左栏）。
 */

import { Input, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useMemo, useState } from "react";
import { dataTypeLabel } from "../model/schema";
import type { WidgetMeta } from "@kortex/form-runtime";
import { panelStyles } from "../shared/styles";

/** 来源三值文案（kx_form_widget.source——BUILTIN/CUSTOM/PLUGIN） */
const SOURCE_LABELS: Record<WidgetMeta["source"], string> = {
  BUILTIN: "内置",
  CUSTOM: "自定义",
  PLUGIN: "插件",
};

/** 来源 tag 色调（三来源视觉区分——内置 muted / 自定义 primary / 插件 violet） */
const SOURCE_TONES: Record<WidgetMeta["source"], "muted" | "primary" | "violet"> = {
  BUILTIN: "muted",
  CUSTOM: "primary",
  PLUGIN: "violet",
};

const styles = stylex.create({
  group: { marginBottom: 14 },
  groupTitle: { color: "var(--kx-fg-muted)", fontSize: 12, marginBottom: 6 },
  grid: {
    display: "grid",
    gap: 6,
    gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
  },
  item: {
    alignItems: "flex-start",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 6,
    borderWidth: 1,
    cursor: "pointer",
    display: "flex",
    flexDirection: "column",
    gap: 4,
    minWidth: 0,
    overflow: "hidden",
    padding: 8,
    textAlign: "left",
    ":hover": { borderColor: "var(--kx-primary)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 1 },
  },
  itemName: { color: "var(--kx-fg)", fontSize: 13 },
  itemMeta: { alignItems: "center", display: "flex", gap: 6, minWidth: 0 },
  itemTypes: {
    color: "var(--kx-fg-muted)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  search: { marginBottom: 10 },
});

export interface WidgetPanelProps {
  /** widget 注册表元数据（form-meta 直读；停用条目由宿主过滤后注入） */
  widgets: readonly WidgetMeta[];
  /** 点击组件项：以该 widget 兼容的首个 dataType 新增字段（apps 层编排 createField） */
  onAddWidget: (widget: WidgetMeta) => void;
  className?: string;
}

interface PanelGroup {
  category: string;
  widgets: WidgetMeta[];
}

function groupWidgets(widgets: readonly WidgetMeta[], fallbackCategory: string): PanelGroup[] {
  const groups = new Map<string, WidgetMeta[]>();
  for (const widget of widgets) {
    const category = widget.category ?? fallbackCategory;
    const bucket = groups.get(category) ?? [];
    bucket.push(widget);
    groups.set(category, bucket);
  }
  return [...groups.entries()].map(([category, items]) => ({
    category,
    widgets: [...items].sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0)),
  }));
}

export function WidgetPanel({ widgets, onAddWidget, className }: WidgetPanelProps) {
  const [keyword, setKeyword] = useState("");
  const filtered = useMemo(() => {
    const text = keyword.trim().toLowerCase();
    if (text === "") return widgets;
    return widgets.filter(
      (widget) =>
        widget.name.toLowerCase().includes(text) || widget.widgetKey.toLowerCase().includes(text),
    );
  }, [widgets, keyword]);
  const groups = useMemo(() => groupWidgets(filtered, "基础组件"), [filtered]);

  return (
    <aside className={className} aria-label="组件面板">
      <div {...stylex.props(panelStyles.header)}>
        <span>组件面板</span>
        <span {...stylex.props(panelStyles.headerHint)}>注册表驱动（form-meta）</span>
      </div>
      {widgets.length > 0 && (
        <div {...stylex.props(styles.search)}>
          <Input
            value={keyword}
            onChange={setKeyword}
            ariaLabel="搜索组件"
            placeholder="搜索组件名称或标识"
          />
        </div>
      )}
      {groups.length === 0 ? (
        <div {...stylex.props(panelStyles.empty)}>
          组件面板由注册表（form-meta）驱动，暂无可用组件
        </div>
      ) : (
        groups.map((group) => (
          <div key={group.category} {...stylex.props(styles.group)}>
            <div {...stylex.props(styles.groupTitle)}>{group.category}</div>
            <div {...stylex.props(styles.grid)}>
              {group.widgets.map((widget) => (
                <button
                  key={widget.widgetKey}
                  type="button"
                  {...stylex.props(styles.item)}
                  title={widget.description ?? widget.name}
                  aria-label={`添加组件 ${widget.name}`}
                  onClick={() => onAddWidget(widget)}
                >
                  <span {...stylex.props(styles.itemName)}>{widget.name}</span>
                  <span {...stylex.props(styles.itemMeta)}>
                    <Tag tone={SOURCE_TONES[widget.source]}>{SOURCE_LABELS[widget.source]}</Tag>
                    <span {...stylex.props(styles.itemTypes)}>
                      {widget.dataTypes.map(dataTypeLabel).join(" / ")}
                    </span>
                  </span>
                </button>
              ))}
            </div>
          </div>
        ))
      )}
    </aside>
  );
}
