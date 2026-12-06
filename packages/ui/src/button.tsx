// 按钮基线（UI 规范 §7：主/次/危险/文字四型 × sm/md 两档；hover = deep 档；禁用 = muted 前景 + surface-2 底）。
// 原生属性全透传（承 v1 形态：StyleX 视觉变体层，无行为拦截）——页面不得再因缺 aria-label / title /
// style / aria-pressed 等能力回退裸 button（2026-12-06 基础组件单源裁定）。
import * as stylex from "@stylexjs/stylex";
import type { ButtonHTMLAttributes, CSSProperties } from "react";
import { joinClassName } from "./class-name";

export type ButtonVariant = "primary" | "secondary" | "danger" | "ghost";
export type ButtonSize = "sm" | "md";

const styles = stylex.create({
  base: {
    alignItems: "center",
    appearance: "none",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontWeight: 500,
    justifyContent: "center",
    gap: 6,
    transition: "background-color .12s ease, border-color .12s ease, color .12s ease",
    whiteSpace: "nowrap",
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
  },
  md: {
    fontSize: 13,
    height: 32,
    paddingInline: 14,
  },
  sm: {
    fontSize: 12.5,
    height: 28,
    paddingInline: 10,
  },
  primary: {
    backgroundColor: "var(--kx-primary)",
    borderColor: "var(--kx-primary)",
    color: "var(--kx-primary-fg)",
    ":hover": { backgroundColor: "var(--kx-primary-deep)", borderColor: "var(--kx-primary-deep)" },
  },
  secondary: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    color: "var(--kx-fg)",
    ":hover": { borderColor: "var(--kx-border-2)" },
  },
  // 危险实底前景复用白前景 token（语义色实底前景未单设 token——§1.3 每色仅主值+soft 两档）
  danger: {
    backgroundColor: "var(--kx-danger)",
    borderColor: "var(--kx-danger)",
    color: "var(--kx-primary-fg)",
    ":hover": { filter: "brightness(0.92)" },
  },
  ghost: {
    backgroundColor: "transparent",
    borderColor: "transparent",
    color: "var(--kx-primary)",
    ":hover": { backgroundColor: "var(--kx-primary-soft)" },
  },
  disabled: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    color: "var(--kx-fg-muted)",
    cursor: "default",
    filter: "none",
    ":hover": {
      backgroundColor: "var(--kx-surface-2)",
      borderColor: "var(--kx-border)",
    },
  },
});

export interface ButtonProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, "style"> {
  variant?: ButtonVariant;
  size?: ButtonSize;
  /** 行内尺寸/边距微调（色与字号走 variant / size，不在此覆写） */
  style?: CSSProperties;
}

export function Button({
  variant = "secondary",
  size = "md",
  disabled = false,
  style,
  className,
  type = "button",
  ...rest
}: ButtonProps) {
  const cls = stylex.props(
    styles.base,
    size === "md" ? styles.md : styles.sm,
    styles[variant],
    disabled && styles.disabled,
  ).className;
  return (
    <button
      type={type}
      disabled={disabled}
      {...rest}
      className={joinClassName(cls, className)}
      style={style}
    />
  );
}
