// 左侧二级导航基线（路由布局方案 §2.1：当前分区常驻左栏，分组标题 + 菜单项；
// 折叠 48px（隐藏文字与徽标）；分区落点导航由壳层供 onNavigate——本包不依赖路由库。
// 底部 footer 槽 = 折叠开关等固定位）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  side: {
    backgroundColor: "var(--kx-surface)",
    borderRight: "1px solid var(--kx-border)",
    boxSizing: "border-box",
    display: "flex",
    flexDirection: "column",
    minHeight: 0,
    width: 216,
  },
  sideCollapsed: {
    width: 48,
  },
  scroll: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    gap: 4,
    minHeight: 0,
    overflowY: "auto",
    padding: "10px 8px 16px",
  },
  scrollCollapsed: {
    alignItems: "center",
    padding: "10px 6px 16px",
  },
  foot: {
    alignItems: "center",
    borderTop: "1px solid var(--kx-border)",
    display: "flex",
    flexShrink: 0,
    justifyContent: "stretch",
  },
  group: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    margin: "10px 8px 4px",
    whiteSpace: "nowrap",
  },
  item: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontSize: 13,
    gap: 8,
    height: 32,
    padding: "0 8px",
    textAlign: "left",
    whiteSpace: "nowrap",
    width: "100%",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  itemCollapsed: {
    justifyContent: "center",
    padding: 0,
    width: 36,
  },
  itemActive: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    fontWeight: 500,
    ":hover": { backgroundColor: "var(--kx-primary-soft)" },
  },
  itemDisabled: {
    color: "var(--kx-fg-muted)",
    cursor: "default",
    opacity: 0.55,
    ":hover": { backgroundColor: "transparent" },
  },
  label: {
    overflow: "hidden",
    textOverflow: "ellipsis",
  },
  count: {
    backgroundColor: "var(--kx-danger-soft)",
    borderRadius: "999px",
    color: "var(--kx-danger)",
    fontSize: 11,
    lineHeight: 1.4,
    marginLeft: "auto",
    padding: "0 6px",
  },
});

export interface SideNavItem {
  /** 高亮键（= 路由 staticData.nav） */
  key: string;
  label: string;
  /** 目标路径；下批/二期未落页项缺省（disabled 渲染） */
  to?: string;
  /** 计数角标（待办数等） */
  badge?: number;
  disabled?: boolean;
  /** 禁用原因（title 提示——§7.3 不隐藏只禁用） */
  disabledReason?: string;
}

export interface SideNavGroup {
  key: string;
  label: string;
  items: readonly SideNavItem[];
}

export function SideNav({
  groups,
  activeKey,
  collapsed = false,
  onNavigate,
  footer,
  ariaLabel = "分区导航",
}: {
  groups: readonly SideNavGroup[];
  activeKey?: string;
  collapsed?: boolean;
  onNavigate: (to: string) => void;
  /** 底部固定位（折叠开关等；不随列表滚动） */
  footer?: ReactNode;
  ariaLabel?: string;
}) {
  return (
    <nav aria-label={ariaLabel} {...stylex.props(styles.side, collapsed && styles.sideCollapsed)}>
      <div {...stylex.props(styles.scroll, collapsed && styles.scrollCollapsed)}>
        {groups.map((group) => (
          <div key={group.key}>
            {!collapsed && <div {...stylex.props(styles.group)}>{group.label}</div>}
            {group.items.map((item) => {
              const active = item.key === activeKey;
              if (item.disabled === true || item.to === undefined) {
                return (
                  <button
                    key={item.key}
                    type="button"
                    disabled
                    title={item.disabledReason}
                    {...stylex.props(
                      styles.item,
                      collapsed && styles.itemCollapsed,
                      styles.itemDisabled,
                    )}
                  >
                    <span {...stylex.props(styles.label)}>{item.label}</span>
                  </button>
                );
              }
              return (
                <button
                  key={item.key}
                  type="button"
                  aria-current={active ? "page" : undefined}
                  onClick={() => {
                    onNavigate(item.to ?? "");
                  }}
                  {...stylex.props(
                    styles.item,
                    collapsed && styles.itemCollapsed,
                    active && styles.itemActive,
                  )}
                >
                  <span {...stylex.props(styles.label)}>{item.label}</span>
                  {item.badge !== undefined && item.badge > 0 && !collapsed && (
                    <span {...stylex.props(styles.count)}>
                      {item.badge > 99 ? "99+" : item.badge}
                    </span>
                  )}
                </button>
              );
            })}
          </div>
        ))}
      </div>
      {footer !== undefined && <div {...stylex.props(styles.foot)}>{footer}</div>}
    </nav>
  );
}
