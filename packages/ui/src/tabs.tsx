// 内联页签基线（UI 规范 §4：P1/P2 的 tab = 内容区顶部内联，不占顶栏；
// 消费位：工作台会话 tab〔R14-e〕、SchemaIoDialog 双 Tab、VersionDrawer 子段等）。
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  row: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 16,
    minHeight: 36,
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
    position: "relative",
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

export interface TabItem {
  key: string;
  label: string;
  /** 计数徽标（绑定总览未绑定数等） */
  badge?: number;
  disabled?: boolean;
}

export function Tabs({
  tabs,
  activeKey,
  onChange,
  ariaLabel = "页签",
}: {
  tabs: readonly TabItem[];
  activeKey: string;
  onChange: (key: string) => void;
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
              if (tab.disabled !== true) onChange(tab.key);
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
