// 分段控件基线（UI 规范 §7 表单控件档——分组控件描边用 border-2 强边框承 §1.1；
// 消费位：linkage 组合 AND/OR、workbench 模式切换等单层互斥组）。
import * as stylex from "@stylexjs/stylex";
import type { HTMLAttributes } from "react";

export interface SegmentedOption<T extends string> {
  value: T;
  label: string;
  disabled?: boolean;
}

const styles = stylex.create({
  group: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border-2)",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    boxSizing: "border-box",
    display: "inline-flex",
    overflow: "hidden",
    padding: 2,
  },
  item: {
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 4,
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    height: 24,
    paddingInline: 10,
    transition: "background-color .12s ease, color .12s ease",
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 1 },
    ":disabled": { cursor: "default", opacity: 0.55 },
  },
  itemActive: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
  md: { fontSize: 12.5 },
  sm: { fontSize: 12 },
});

export interface SegmentedProps<T extends string> extends Omit<
  HTMLAttributes<HTMLDivElement>,
  "style" | "onChange" | "aria-label"
> {
  value: T;
  onChange: (value: T) => void;
  options: readonly SegmentedOption<T>[];
  size?: "sm" | "md";
  /** 整组停用（单项停用由 option 承载；只读视角同此） */
  disabled?: boolean;
  ariaLabel?: string;
}

export function Segmented<T extends string>({
  value,
  onChange,
  options,
  size: s = "md",
  disabled = false,
  ariaLabel,
  ...rest
}: SegmentedProps<T>) {
  return (
    <div
      role="radiogroup"
      aria-label={ariaLabel}
      {...rest}
      {...stylex.props(styles.group, s === "sm" && styles.sm)}
    >
      {options.map((option) => {
        const active = option.value === value;
        return (
          <button
            key={option.value}
            type="button"
            role="radio"
            aria-checked={active}
            disabled={disabled || option.disabled === true}
            onClick={() => {
              onChange(option.value);
            }}
            {...stylex.props(styles.item, s === "md" && styles.md, active && styles.itemActive)}
          >
            {option.label}
          </button>
        );
      })}
    </div>
  );
}
