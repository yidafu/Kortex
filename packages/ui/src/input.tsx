// 文本输入基线（UI 规范 §7 表单控件：高 32/sm 28；focus = primary 2px 外描边（focus-visible）；
// 校验错误 = danger 描边；mono 变体承 §1.4 mono 字体栈——键名/表达式录入位）。
// 原生属性全透传（readOnly / maxLength / data-* 等——页面与 form-runtime 控件不再因缺属性回退裸 input）。
import * as stylex from "@stylexjs/stylex";
import type {
  CSSProperties,
  InputHTMLAttributes,
  ReactNode,
  Ref,
  TextareaHTMLAttributes,
} from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  field: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    fontFamily: "var(--kx-font-sans)",
    width: "100%",
    ":focus": { outline: "none", borderColor: "var(--kx-border-2)" },
    ":focusVisible": {
      borderColor: "var(--kx-primary)",
      outline: "2px solid var(--kx-primary)",
      outlineOffset: "0px",
    },
  },
  placeholder: {
    "::placeholder": { color: "var(--kx-fg-muted)" },
  },
  md: {
    fontSize: 13,
    height: 32,
    paddingInline: "10px",
  },
  sm: {
    fontSize: 12.5,
    height: 28,
    paddingInline: "8px",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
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
  textarea: {
    fontSize: 12.5,
    lineHeight: 1.55,
    padding: "8px",
    resize: "vertical",
  },
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.55,
    marginTop: "4px",
  },
  hintDanger: {
    color: "var(--kx-danger)",
  },
});

export type FieldSize = "sm" | "md";

export interface InputProps extends Omit<
  InputHTMLAttributes<HTMLInputElement>,
  "style" | "className" | "size" | "value" | "onChange"
> {
  value: string;
  /** 值变更（缺省可省——只读回显位；控件仍受控，React 不告警） */
  onChange?: (value: string) => void;
  ref?: Ref<HTMLInputElement>;
  /** 失焦回调（blur 提交语义——属性面板等草稿态提交位） */
  onBlur?: () => void;
  size?: FieldSize;
  /** 校验错误态（danger 描边；说明文案由调用方以行内 12px danger 呈现） */
  invalid?: boolean;
  /** mono 变体（键名 / 表达式 / SQL 录入位——§1.4） */
  mono?: boolean;
  ariaLabel?: string;
  /** 宽度覆写（缺省 100% 撑满宿主；筛选栏等内联场景给定值防拉满整行——§4 P1 筛选栏内联 sm 档） */
  width?: string | number;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function Input({
  value,
  onChange,
  onBlur,
  size: s = "md",
  invalid = false,
  mono = false,
  ariaLabel,
  width,
  disabled = false,
  style,
  className,
  type = "text",
  ...rest
}: InputProps) {
  const cls = stylex.props(
    styles.field,
    styles.placeholder,
    s === "md" ? styles.md : styles.sm,
    mono && styles.mono,
    invalid && styles.invalid,
    disabled && styles.disabled,
  ).className;
  return (
    <input
      type={type}
      value={value}
      disabled={disabled}
      aria-label={ariaLabel}
      aria-invalid={invalid || undefined}
      onChange={(event) => {
        onChange?.(event.target.value);
      }}
      onBlur={onBlur}
      {...rest}
      className={joinClassName(cls, className)}
      style={{ ...(width !== undefined ? { width } : {}), ...style }}
    />
  );
}

export interface TextareaProps extends Omit<
  TextareaHTMLAttributes<HTMLTextAreaElement>,
  "style" | "className" | "value" | "onChange"
> {
  value: string;
  /** 值变更（缺省可省——只读回显位；控件仍受控，React 不告警） */
  onChange?: (value: string) => void;
  ref?: Ref<HTMLTextAreaElement>;
  /** 校验错误态（danger 描边） */
  invalid?: boolean;
  /** mono 变体（脚本三键编辑器 = CodeEditor 形态：mono + 固定行数——§2-3） */
  mono?: boolean;
  ariaLabel?: string;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

/** 多行文本（脚本编辑器 = mono + 固定行数形态，纵向可拉伸） */
export function Textarea({
  value,
  onChange,
  rows = 4,
  invalid = false,
  mono = false,
  ariaLabel,
  disabled = false,
  style,
  className,
  ...rest
}: TextareaProps) {
  const cls = stylex.props(
    styles.field,
    styles.placeholder,
    styles.textarea,
    mono && styles.mono,
    invalid && styles.invalid,
    disabled && styles.disabled,
  ).className;
  return (
    <textarea
      rows={rows}
      value={value}
      disabled={disabled}
      aria-label={ariaLabel}
      aria-invalid={invalid || undefined}
      onChange={(event) => {
        onChange?.(event.target.value);
      }}
      {...rest}
      className={joinClassName(cls, className)}
      style={style}
    />
  );
}

/** 行内说明（12px danger——校验错误行内说明 / 字段提示共用位） */
export function FieldHint({
  tone = "muted",
  children,
}: {
  tone?: "muted" | "danger";
  children: ReactNode;
}) {
  return (
    <div {...stylex.props(styles.hint, tone === "danger" && styles.hintDanger)}>{children}</div>
  );
}
