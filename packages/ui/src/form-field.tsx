// 表单字段块基线（UI 规范 §7 表单控件档：label 13 + 必填星 + 控件 + 提示/错误行 12）。
// form-runtime FieldBlock 与管理页表单位的单源——字段块结构（标签/必填/错误回显）不再手写。
// data-kx-* 为结构钩子（测试与 E2E 的稳定锚：字段/必填/提示/错误），视觉全部走本件。
import * as stylex from "@stylexjs/stylex";
import type { CSSProperties, HTMLAttributes, ReactNode } from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  field: {
    display: "flex",
    flexDirection: "column",
    gap: 4,
    minWidth: 0,
  },
  label: {
    color: "var(--kx-fg)",
    fontSize: 13,
    lineHeight: 1.55,
  },
  required: {
    color: "var(--kx-danger)",
    marginLeft: 2,
  },
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.55,
  },
  error: {
    color: "var(--kx-danger)",
    fontSize: 12,
    lineHeight: 1.55,
  },
});

export interface FormFieldProps extends Omit<HTMLAttributes<HTMLDivElement>, "style"> {
  /** 字段标签（缺省不渲染标签行） */
  label?: ReactNode;
  /** 必填星（danger 色，aria-hidden——必填语义由控件自身 required / aria-required 承载） */
  required?: boolean;
  /** 说明行（muted 12） */
  hint?: ReactNode;
  /** 错误行（danger 12 + role=alert；给定即覆盖 hint 呈现位之后追加） */
  error?: ReactNode;
  children: ReactNode;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function FormField({
  label,
  required = false,
  hint,
  error,
  style,
  className,
  children,
  ...rest
}: FormFieldProps) {
  return (
    <div
      data-kx-field=""
      {...rest}
      className={joinClassName(stylex.props(styles.field).className, className)}
      style={style}
    >
      {label !== undefined && (
        <label {...stylex.props(styles.label)}>
          {label}
          {required && (
            <span aria-hidden="true" data-kx-required="" {...stylex.props(styles.required)}>
              *
            </span>
          )}
        </label>
      )}
      {children}
      {hint !== undefined && hint !== "" && (
        <div data-kx-hint="" {...stylex.props(styles.hint)}>
          {hint}
        </div>
      )}
      {error !== undefined && error !== "" && (
        <div role="alert" data-kx-error="" {...stylex.props(styles.error)}>
          {error}
        </div>
      )}
    </div>
  );
}
