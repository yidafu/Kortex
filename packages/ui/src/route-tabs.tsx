// 路由页签基线（路由布局方案 §5.2：页签 = 子路由，切页签改 URL；视觉承 Tabs 基线，
// 但每项携带目标路径、由壳层/页面接 router 导航——本包不依赖路由库）。
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  row: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 16,
    minHeight: 36,
    marginBottom: 12,
  },
  tab: {
    backgroundColor: "transparent",
    borderStyle: "none",
    borderBottom: "2px solid transparent",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    paddingBottom: 6,
    paddingTop: 8,
    ":hover": { color: "var(--kx-fg)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  active: {
    borderBottomColor: "var(--kx-primary)",
    color: "var(--kx-primary)",
    fontWeight: 500,
    ":hover": { color: "var(--kx-primary)" },
  },
  disabled: {
    color: "var(--kx-fg-muted)",
    cursor: "default",
    opacity: 0.6,
    ":hover": { color: "var(--kx-fg-muted)" },
  },
  badge: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    borderRadius: "999px",
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-primary)",
    fontSize: 12,
    lineHeight: 1,
    marginLeft: 4,
    padding: "2px 6px",
  },
});

export interface RouteTabItem {
  key: string;
  label: string;
  /** 页签目标路径（子路由；plain 路由 = 概览页签） */
  to: string;
  badge?: number;
  disabled?: boolean;
}

export function RouteTabs({
  tabs,
  activeKey,
  onNavigate,
  ariaLabel = "页签",
}: {
  tabs: readonly RouteTabItem[];
  activeKey: string;
  onNavigate: (to: string) => void;
  ariaLabel?: string;
}) {
  return (
    <div role="tablist" aria-label={ariaLabel} {...stylex.props(styles.row)}>
      {tabs.map((tab) => {
        const active = tab.key === activeKey;
        return (
          <button
            key={tab.key}
            type="button"
            role="tab"
            aria-selected={active}
            disabled={tab.disabled === true}
            onClick={() => {
              if (tab.disabled !== true) onNavigate(tab.to);
            }}
            {...stylex.props(
              styles.tab,
              active && styles.active,
              tab.disabled === true && styles.disabled,
            )}
          >
            {tab.label}
            {tab.badge !== undefined && tab.badge > 0 && (
              <span {...stylex.props(styles.badge)}>{tab.badge}</span>
            )}
          </button>
        );
      })}
    </div>
  );
}
