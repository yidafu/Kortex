// 空态基线（UI 规范 §7：居中 16px 图标（muted）+ 一行 12.5px muted 文案 + 可选主操作）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  wrap: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    flexDirection: "column",
    gap: 8,
    justifyContent: "center",
    padding: 24,
    textAlign: "center",
  },
  icon: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    height: 16,
  },
  text: {
    fontSize: 12.5,
    lineHeight: 1.55,
  },
});

export interface EmptyProps {
  /** 16px muted 图标（内联 SVG 或图标节点；图标不作唯一语义载体——§10） */
  icon?: ReactNode;
  text: ReactNode;
  /** 可选主操作（按钮等） */
  action?: ReactNode;
}

export function Empty({ icon, text, action }: EmptyProps) {
  return (
    <div {...stylex.props(styles.wrap)}>
      {icon !== undefined && (
        <span aria-hidden="true" {...stylex.props(styles.icon)}>
          {icon}
        </span>
      )}
      <div {...stylex.props(styles.text)}>{text}</div>
      {action !== undefined && action}
    </div>
  );
}
