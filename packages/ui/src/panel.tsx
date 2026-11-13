// 卡片基线（UI 规范 §7：surface 底 + border + 圆角 10 + 卡片阴影；卡头行 = 14px/600 标题 +
// 12px muted 提示 + 右侧操作位；卡头卡体以 border 分隔）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 10,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    minWidth: 0,
  },
  header: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 8,
    justifyContent: "space-between",
    minHeight: 40,
    paddingBottom: 8,
    paddingInline: 16,
    paddingTop: 12,
  },
  titleRow: {
    alignItems: "baseline",
    display: "flex",
    gap: 8,
    minWidth: 0,
  },
  title: {
    fontSize: 14,
    fontWeight: 600,
    margin: 0,
  },
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  actions: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 8,
  },
  body: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    padding: 16,
  },
  bodyFlush: { padding: 0 },
});

export interface PanelProps {
  title?: ReactNode;
  /** 卡头 12px muted 提示 */
  hint?: ReactNode;
  /** 卡头右侧操作位 */
  actions?: ReactNode;
  /** 卡体贴边形态（内嵌表格等零 padding 场景） */
  flush?: boolean;
  children: ReactNode;
}

export function Panel({ title, hint, actions, flush = false, children }: PanelProps) {
  const hasHeader = title !== undefined || actions !== undefined;
  return (
    <section {...stylex.props(styles.card)}>
      {hasHeader && (
        <header {...stylex.props(styles.header)}>
          <div {...stylex.props(styles.titleRow)}>
            {title !== undefined && <h3 {...stylex.props(styles.title)}>{title}</h3>}
            {hint !== undefined && <span {...stylex.props(styles.hint)}>{hint}</span>}
          </div>
          {actions !== undefined && <div {...stylex.props(styles.actions)}>{actions}</div>}
        </header>
      )}
      <div {...stylex.props(styles.body, flush && styles.bodyFlush)}>{children}</div>
    </section>
  );
}
