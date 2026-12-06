// 顶栏分区导航（路由布局方案 §2.1：顶栏三分区保留为分区切换钮——二级导航常驻左栏 SideNav，
// 顶栏不再承载下拉面板；current 分区 = 主色 + 2px 下划线；分区落点导航由壳层供 onNavigate）。
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  nav: {
    alignItems: "stretch",
    alignSelf: "stretch",
    display: "flex",
    position: "relative",
  },
  part: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 6,
    paddingInline: 14,
    position: "relative",
    ":hover": { color: "var(--kx-fg)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  partCurrent: {
    color: "var(--kx-primary)",
    fontWeight: 500,
    ":hover": { color: "var(--kx-primary)" },
  },
  partDivider: {
    borderLeft: "1px solid var(--kx-border)",
  },
  partCurrentBar: {
    "::after": {
      backgroundColor: "var(--kx-primary)",
      bottom: 0,
      content: "",
      height: 2,
      left: 14,
      position: "absolute",
      right: 14,
    },
  },
});

export interface TopNavZone {
  key: string;
  label: string;
  /** 分区落点（点击分区钮导航的目标——工作台/设计中心/系统管理各一级页） */
  to: string;
  current?: boolean;
}

/** AppShell 顶栏三分区切换（UI 规范 §3 + 路由布局方案 §2.1；壳级组件落 @kortex/ui） */
export function TopNav({
  zones,
  onNavigate,
}: {
  zones: readonly TopNavZone[];
  onNavigate?: (to: string) => void;
}) {
  return (
    <nav {...stylex.props(styles.nav)} aria-label="全局分区">
      {zones.map((zone, index) => (
        <button
          key={zone.key}
          type="button"
          aria-current={zone.current === true ? "true" : undefined}
          onClick={() => {
            onNavigate?.(zone.to);
          }}
          {...stylex.props(
            styles.part,
            zone.current === true && styles.partCurrent,
            zone.current === true && styles.partCurrentBar,
            index > 0 && styles.partDivider,
          )}
        >
          {zone.label}
        </button>
      ))}
    </nav>
  );
}
