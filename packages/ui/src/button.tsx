// 按钮基线（UI 规范 §7：主/次/危险/文字四型 × sm/md 两档；hover = deep 档；禁用 = muted 前景 + surface-2 底）。
import * as stylex from "@stylexjs/stylex";
import type { ButtonHTMLAttributes, ReactNode } from "react";

export type ButtonVariant = "primary" | "secondary" | "danger" | "ghost";
export type ButtonSize = "sm" | "md";

const styles = stylex.create({
  base: {
    alignItems: "center",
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

export interface ButtonProps extends Pick<ButtonHTMLAttributes<HTMLButtonElement>, "type"> {
  variant?: ButtonVariant;
  size?: ButtonSize;
  disabled?: boolean;
  onClick?: () => void;
  children: ReactNode;
}

export function Button({
  variant = "secondary",
  size: s = "md",
  disabled = false,
  onClick,
  type = "button",
  children,
}: ButtonProps) {
  return (
    <button
      type={type}
      disabled={disabled}
      onClick={() => {
        if (!disabled) onClick?.();
      }}
      {...stylex.props(
        styles.base,
        s === "md" ? styles.md : styles.sm,
        styles[variant],
        disabled && styles.disabled,
      )}
    >
      {children}
    </button>
  );
}
