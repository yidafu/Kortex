// 文字链接钮基线（UI 规范 §7 按钮族 ghost 文字形态收编：无框纯文字、12.5px；缺省 hover 才显
// 下划线，underline = 常显下划线「返回 / 查看详情」位；tone = primary / muted / danger）。
// 原生属性全透传（同 Button）——页面各处手抄的 link 样式常量一律收编至此。
import * as stylex from "@stylexjs/stylex";
import type { ButtonHTMLAttributes, CSSProperties } from "react";
import { joinClassName } from "./class-name";

export type LinkButtonTone = "primary" | "muted" | "danger";

const styles = stylex.create({
  base: {
    appearance: "none",
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    gap: 4,
    padding: 0,
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":hover": { color: "var(--kx-primary-deep)", textDecoration: "underline" },
  },
  underlined: { textDecoration: "underline" },
  muted: {
    color: "var(--kx-fg-muted)",
    ":hover": { color: "var(--kx-fg)", textDecoration: "underline" },
  },
  danger: {
    color: "var(--kx-danger)",
    ":hover": { color: "var(--kx-danger)", textDecoration: "underline" },
  },
  disabled: {
    color: "var(--kx-fg-muted)",
    cursor: "default",
    opacity: 0.55,
    textDecoration: "none",
  },
  mono: { fontFamily: "var(--kx-font-mono)" },
  sm: { fontSize: 12 },
});

export interface LinkButtonProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, "style"> {
  tone?: LinkButtonTone;
  /** 常显下划线（缺省仅 hover 显） */
  underline?: boolean;
  /** 键名 / 代码记号文案（§1.4 mono） */
  mono?: boolean;
  size?: "sm" | "md";
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
}

export function LinkButton({
  tone = "primary",
  underline = false,
  mono = false,
  size = "md",
  disabled = false,
  style,
  className,
  type = "button",
  ...rest
}: LinkButtonProps) {
  const cls = stylex.props(
    styles.base,
    underline && styles.underlined,
    tone === "muted" && styles.muted,
    tone === "danger" && styles.danger,
    disabled && styles.disabled,
    mono && styles.mono,
    size === "sm" && styles.sm,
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
