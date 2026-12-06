// 图标钮基线（UI 规范 §7 按钮族——钮内仅图标：方形无文案，可达名必填；ghost 缺省 = 透明底
// hover 浅底，secondary = 描边档，danger = 危险操作悬停红）。原生属性全透传（同 Button）。
import * as stylex from "@stylexjs/stylex";
import type { ButtonHTMLAttributes, CSSProperties } from "react";
import { joinClassName } from "./class-name";

export type IconButtonVariant = "ghost" | "secondary" | "danger";
export type IconButtonSize = "xs" | "sm" | "md";

const styles = stylex.create({
  base: {
    alignItems: "center",
    appearance: "none",
    backgroundColor: "transparent",
    borderColor: "transparent",
    borderStyle: "solid",
    borderRadius: 6,
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    display: "inline-flex",
    flexShrink: 0,
    justifyContent: "center",
    padding: 0,
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":hover": { backgroundColor: "var(--kx-surface-2)", color: "var(--kx-fg)" },
  },
  secondary: {
    borderColor: "var(--kx-border)",
  },
  danger: {
    ":hover": { backgroundColor: "var(--kx-danger-soft)", color: "var(--kx-danger)" },
  },
  disabled: {
    color: "var(--kx-fg-muted)",
    cursor: "default",
    opacity: 0.55,
  },
  md: { height: 28, width: 28 },
  sm: { height: 24, width: 24 },
  xs: { height: 20, width: 20 },
});

export interface IconButtonProps extends Omit<
  ButtonHTMLAttributes<HTMLButtonElement>,
  "style" | "aria-label"
> {
  /** 可达名（钮内仅图标——必填，图标不作唯一语义载体） */
  "aria-label": string;
  variant?: IconButtonVariant;
  size?: IconButtonSize;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
}

export function IconButton({
  variant = "ghost",
  size = "md",
  disabled = false,
  style,
  className,
  type = "button",
  ...rest
}: IconButtonProps) {
  const cls = stylex.props(
    styles.base,
    variant === "secondary" && styles.secondary,
    variant === "danger" && styles.danger,
    disabled && styles.disabled,
    styles[size],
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
