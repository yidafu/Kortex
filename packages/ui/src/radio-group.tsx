// 单选组基线（UI 规范 §7 表单控件档；行为原语 = 原生 radio + fieldset——互斥与键盘方向键
// 零成本，主题安全同 Checkbox 经 accent-color 取主色）。按钮式单选（分段控件形态）走 Segmented。
import * as stylex from "@stylexjs/stylex";
import type { CSSProperties, HTMLAttributes, ReactNode } from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  group: {
    borderStyle: "none",
    display: "flex",
    flexDirection: "column",
    gap: 8,
    margin: 0,
    minWidth: 0,
    padding: 0,
  },
  inline: {
    flexDirection: "row",
    flexWrap: "wrap",
    gap: "6px 16px",
  },
  item: {
    alignItems: "center",
    cursor: "pointer",
    display: "inline-flex",
    gap: 6,
  },
  itemDisabled: {
    cursor: "default",
  },
  radio: {
    accentColor: "var(--kx-primary)",
    cursor: "pointer",
    flexShrink: 0,
    height: 14,
    margin: 0,
    width: 14,
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":disabled": { cursor: "default", opacity: 0.55 },
  },
  label: {
    color: "var(--kx-fg)",
    fontSize: 13,
  },
});

export interface RadioGroupOption<T extends string> {
  value: T;
  label: ReactNode;
  disabled?: boolean;
}

export interface RadioGroupProps<T extends string> extends Omit<
  HTMLAttributes<HTMLFieldSetElement>,
  "style" | "onChange" | "defaultValue"
> {
  /** 当前值（null / undefined = 全未选） */
  value?: T | null;
  onChange: (value: T) => void;
  options: readonly RadioGroupOption<T>[];
  disabled?: boolean;
  /** 原生 name（同组互斥锚；缺省不写） */
  name?: string;
  ariaLabel?: string;
  /** 行内平铺（缺省纵向排布） */
  inline?: boolean;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function RadioGroup<T extends string>({
  value,
  onChange,
  options,
  disabled = false,
  name,
  ariaLabel,
  inline = false,
  style,
  className,
  ...rest
}: RadioGroupProps<T>) {
  return (
    <fieldset
      aria-label={ariaLabel}
      {...rest}
      className={joinClassName(
        stylex.props(styles.group, inline && styles.inline).className,
        className,
      )}
      style={style}
    >
      {options.map((option) => {
        const off = disabled || option.disabled === true;
        return (
          <label key={option.value} {...stylex.props(styles.item, off && styles.itemDisabled)}>
            <input
              type="radio"
              name={name}
              value={option.value}
              checked={value === option.value}
              disabled={off}
              onChange={() => onChange(option.value)}
              {...stylex.props(styles.radio)}
            />
            <span {...stylex.props(styles.label)}>{option.label}</span>
          </label>
        );
      })}
    </fieldset>
  );
}
