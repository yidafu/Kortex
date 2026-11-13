// 分段控件基线（UI 规范 §7 表单控件档——分组控件描边用 border-2 强边框承 §1.1；
// 消费位：linkage 组合 AND/OR、workbench 模式切换等单层互斥组）。
import * as stylex from "@stylexjs/stylex";

export interface SegmentedOption<T extends string> {
  value: T;
  label: string;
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
  },
  itemActive: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
  md: { fontSize: 12.5 },
  sm: { fontSize: 12 },
});

export interface SegmentedProps<T extends string> {
  value: T;
  onChange: (value: T) => void;
  options: readonly SegmentedOption<T>[];
  size?: "sm" | "md";
  ariaLabel?: string;
}

export function Segmented<T extends string>({
  value,
  onChange,
  options,
  size: s = "md",
  ariaLabel,
}: SegmentedProps<T>) {
  return (
    <div
      role="radiogroup"
      aria-label={ariaLabel}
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
