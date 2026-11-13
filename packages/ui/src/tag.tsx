// 徽标与 mono 键名胶囊基线（UI 规范 §6 状态徽标 = soft 底 + 语义色前景 + color-mix 30% 描边 + 12px，
// 药丸档圆角；带状态点时点径 6px 同色；§7 mono 键名胶囊族——几何全等、前景按语义取色）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

export type TagTone =
  | "primary"
  | "success"
  | "danger"
  | "warning"
  | "violet"
  | "muted"
  | /** 草稿态：muted 虚线描边（§6 启停两轴行） */ "draft";

const styles = stylex.create({
  tag: {
    alignItems: "center",
    borderStyle: "solid",
    borderRadius: "999px",
    borderWidth: 1,
    boxSizing: "border-box",
    display: "inline-flex",
    fontSize: 12,
    gap: 4,
    height: 20,
    lineHeight: 1,
    paddingInline: 8,
    whiteSpace: "nowrap",
  },
  dot: {
    borderRadius: "50%",
    display: "inline-block",
    height: 6,
    width: 6,
  },
  draft: { borderStyle: "dashed" },
  primary: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    color: "var(--kx-primary)",
  },
  success: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
    color: "var(--kx-success)",
  },
  danger: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    color: "var(--kx-danger)",
  },
  warning: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    color: "var(--kx-warning)",
  },
  violet: {
    backgroundColor: "var(--kx-violet-soft)",
    borderColor: "color-mix(in srgb, var(--kx-violet) 30%, transparent)",
    color: "var(--kx-violet)",
  },
  muted: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    color: "var(--kx-fg-muted)",
  },
});

const dotColor: Record<Exclude<TagTone, "draft">, string> = {
  primary: "var(--kx-primary)",
  success: "var(--kx-success)",
  danger: "var(--kx-danger)",
  warning: "var(--kx-warning)",
  violet: "var(--kx-violet)",
  muted: "var(--kx-fg-muted)",
};

export interface TagProps {
  tone?: TagTone;
  /** 前置状态点（6px 同色——§7） */
  dot?: boolean;
  children: ReactNode;
}

export function Tag({ tone = "muted", dot = false, children }: TagProps) {
  const toneKey = tone === "draft" ? "muted" : tone;
  return (
    <span {...stylex.props(styles.tag, styles[toneKey], tone === "draft" && styles.draft)}>
      {dot && <span {...stylex.props(styles.dot)} style={{ backgroundColor: dotColor[toneKey] }} />}
      {children}
    </span>
  );
}

/** mono 键名胶囊族（§7：mono 12px + padding 1px 6px + 圆角 4 + 1px 描边；前景按语义取色） */
export type KeyCapTone = "violet" | "muted" | "warning" | "primary";

const capStyles = stylex.create({
  cap: {
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 4,
    boxSizing: "border-box",
    display: "inline-block",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    lineHeight: 1.5,
    padding: "1px 6px",
    whiteSpace: "nowrap",
  },
  violet: {
    borderColor: "color-mix(in srgb, var(--kx-violet) 30%, transparent)",
    color: "var(--kx-violet)",
  },
  muted: {
    borderColor: "var(--kx-border)",
    color: "var(--kx-fg-muted)",
  },
  warning: {
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    color: "var(--kx-warning)",
  },
  primary: {
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    color: "var(--kx-primary)",
  },
});

export function KeyCap({ tone = "muted", children }: { tone?: KeyCapTone; children: ReactNode }) {
  return <span {...stylex.props(capStyles.cap, capStyles[tone])}>{children}</span>;
}
