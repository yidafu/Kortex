// 复选框基线（UI 规范 §7 表单控件档；行为原语 = 原生 checkbox——表单语义与键盘零成本，
// 主题安全经 accent-color 取主色 token、双主题随 color-scheme）。
// 原生属性全透传（同 Button）；label = 可选行内文案（给定即以 <label> 包裹，点文案即切换）。
import * as stylex from "@stylexjs/stylex";
import type { CSSProperties, InputHTMLAttributes, ReactNode } from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  box: {
    accentColor: "var(--kx-primary)",
    cursor: "pointer",
    flexShrink: 0,
    height: 14,
    margin: 0,
    width: 14,
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":disabled": { cursor: "default", opacity: 0.55 },
  },
  wrap: {
    alignItems: "center",
    cursor: "pointer",
    display: "inline-flex",
    gap: 6,
  },
  label: {
    color: "var(--kx-fg)",
    fontSize: 13,
  },
  wrapDisabled: {
    cursor: "default",
  },
});

export interface CheckboxProps extends Omit<
  InputHTMLAttributes<HTMLInputElement>,
  "type" | "style" | "className" | "checked" | "onChange"
> {
  checked: boolean;
  onChange: (checked: boolean) => void;
  /** 行内文案（无文案时须给 aria-label——图标/纯勾选框不作唯一语义载体） */
  label?: ReactNode;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function Checkbox({
  checked,
  onChange,
  label,
  disabled = false,
  style,
  className,
  ...rest
}: CheckboxProps) {
  const box = (
    <input
      type="checkbox"
      checked={checked}
      disabled={disabled}
      onChange={(event) => onChange(event.currentTarget.checked)}
      {...rest}
      className={
        label === undefined
          ? joinClassName(stylex.props(styles.box).className, className)
          : stylex.props(styles.box).className
      }
      style={label === undefined ? style : undefined}
    />
  );
  if (label === undefined) return box;
  const wrap = joinClassName(
    stylex.props(styles.wrap, disabled && styles.wrapDisabled).className,
    className,
  );
  return (
    <label className={wrap} style={style}>
      {box}
      <span {...stylex.props(styles.label)}>{label}</span>
    </label>
  );
}
