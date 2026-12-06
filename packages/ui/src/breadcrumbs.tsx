// 面包屑基线（路由布局方案 §7.2：分区 / 分组 / 模块 / 当前页；末级用页面标题；
// 数据源 = 路由 staticData（apps/web 壳层供 items），本件只管视觉。12px muted，可点击逐级返回）。
import * as stylex from "@stylexjs/stylex";

export interface Crumb {
  label: string;
  /** 可点击返回的目标路径；缺省 = 当前级（纯文本） */
  to?: string;
}

const styles = stylex.create({
  nav: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    fontSize: 12,
    gap: 6,
    minHeight: 24,
    padding: "4px 0 8px",
  },
  link: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "inherit",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    padding: 0,
    ":hover": { color: "var(--kx-primary)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
  },
  current: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  sep: {
    color: "var(--kx-fg-muted)",
    opacity: 0.6,
  },
  cell: {
    alignItems: "center",
    display: "inline-flex",
  },
});

export function Breadcrumbs({
  items,
  onNavigate,
  ariaLabel = "面包屑",
}: {
  items: readonly Crumb[];
  /** 路由导航回调（apps/web 供 navigate；缺省退化为 <a href> 原生跳转） */
  onNavigate?: (to: string) => void;
  ariaLabel?: string;
}) {
  return (
    <nav aria-label={ariaLabel} {...stylex.props(styles.nav)}>
      {items.map((item, i) => {
        const last = i === items.length - 1;
        return (
          <span key={`${item.label}-${i}`} {...stylex.props(styles.cell, last && styles.current)}>
            {item.to !== undefined && !last ? (
              <button
                type="button"
                onClick={() => onNavigate?.(item.to ?? "")}
                {...stylex.props(styles.link)}
              >
                {item.label}
              </button>
            ) : (
              item.label
            )}
            {!last && (
              <span aria-hidden="true" {...stylex.props(styles.sep)}>
                {" / "}
              </span>
            )}
          </span>
        );
      })}
    </nav>
  );
}
