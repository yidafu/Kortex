// 下拉选择基线（UI 规范 §7 表单控件档；行为原语 = 原生 select——键盘可达与表单语义零成本，
// 视觉层 StyleX + token；Radix 承担弹层/焦点复杂原语，选择器文本域场景原生够用）。
// 原生属性全透传（onBlur / data-* 等——页面与 form-runtime 控件不再因缺属性回退裸 select）。
import * as stylex from "@stylexjs/stylex";
import type { CSSProperties, SelectHTMLAttributes } from "react";
import { joinClassName } from "./class-name";

export interface SelectOption {
  value: string;
  label: string;
  disabled?: boolean;
}

const styles = stylex.create({
  select: {
    appearance: "auto",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    fontFamily: "var(--kx-font-sans)",
    paddingInline: 8,
    width: "100%",
    ":focus": { outline: "none", borderColor: "var(--kx-border-2)" },
    ":focusVisible": {
      borderColor: "var(--kx-primary)",
      outline: "2px solid var(--kx-primary)",
      outlineOffset: 0,
    },
  },
  md: {
    fontSize: 13,
    height: 32,
  },
  sm: {
    fontSize: 12.5,
    height: 28,
  },
  invalid: {
    borderColor: "var(--kx-danger)",
    ":focusVisible": {
      borderColor: "var(--kx-danger)",
      outline: "2px solid var(--kx-danger)",
    },
  },
  disabled: {
    backgroundColor: "var(--kx-surface-2)",
    color: "var(--kx-fg-muted)",
    cursor: "default",
  },
  // 选项为代码记号（SQL 类型 / 键名）时的 mono 变体——§1.4 键名与 SQL 用 mono
  mono: {
    fontFamily: "var(--kx-font-mono)",
  },
});

export interface SelectProps extends Omit<
  SelectHTMLAttributes<HTMLSelectElement>,
  "style" | "className" | "size" | "value" | "onChange" | "children"
> {
  value: string;
  onChange: (value: string) => void;
  options: readonly SelectOption[];
  size?: "sm" | "md";
  invalid?: boolean;
  /** 占位项（value=""；承载「未设置」清空语义——dictKey 选择器先例） */
  placeholder?: string;
  ariaLabel?: string;
  /** 宽度覆写（缺省 100% 撑满宿主；筛选栏等内联场景给定值防拉满整行——§4 P1 筛选栏内联 sm 档） */
  width?: string | number;
  /** mono 变体（选项为 SQL 类型 / 键名等代码记号） */
  mono?: boolean;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function Select({
  value,
  onChange,
  options,
  size: s = "md",
  invalid = false,
  disabled = false,
  placeholder,
  ariaLabel,
  width,
  mono = false,
  style,
  className,
  ...rest
}: SelectProps) {
  const cls = stylex.props(
    styles.select,
    s === "md" ? styles.md : styles.sm,
    invalid && styles.invalid,
    disabled && styles.disabled,
    mono && styles.mono,
  ).className;
  return (
    <select
      value={value}
      disabled={disabled}
      aria-label={ariaLabel}
      aria-invalid={invalid || undefined}
      onChange={(event) => {
        onChange(event.target.value);
      }}
      {...rest}
      className={joinClassName(cls, className)}
      style={{ ...(width !== undefined ? { width } : {}), ...style }}
    >
      {placeholder !== undefined && <option value="">{placeholder}</option>}
      {options.map((option) => (
        <option key={option.value} value={option.value} disabled={option.disabled === true}>
          {option.label}
        </option>
      ))}
    </select>
  );
}
