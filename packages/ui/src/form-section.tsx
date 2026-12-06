// 表单分节基线（UI 规范 §7 分节：节题 14/600 + 多列栅格容器；无栅格 = 字段直排）。
// form-runtime SectionBlock 的单源——列数与跨列由 data-columns / data-kx-span 承载，栅格在此落定。
import * as stylex from "@stylexjs/stylex";
import type { CSSProperties, HTMLAttributes, ReactNode } from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  section: {
    display: "block",
    marginBlock: 8,
    minWidth: 0,
  },
  grid: {
    display: "grid",
    gap: "12px 16px",
  },
  title: {
    color: "var(--kx-fg)",
    fontSize: 14,
    fontWeight: 600,
    margin: "0 0 8px",
  },
  item: {
    minWidth: 0,
  },
});

export interface FormSectionProps extends Omit<HTMLAttributes<HTMLElement>, "style"> {
  /** 节题（缺省无标题行——data-kx-section 落空串） */
  title?: string;
  /** 栅格列数（缺省 1 = 字段直排） */
  columns?: number;
  /** 悬空字段归集节（未分组 / 无归属）——警示节标记 */
  warning?: boolean;
  children: ReactNode;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function FormSection({
  title,
  columns = 1,
  warning = false,
  style,
  className,
  children,
  ...rest
}: FormSectionProps) {
  const grid = columns > 1;
  const template: CSSProperties = grid
    ? { gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }
    : {};
  return (
    <section
      data-kx-section={title ?? ""}
      data-columns={columns}
      data-kx-warning={warning ? "" : undefined}
      {...rest}
      className={joinClassName(
        stylex.props(styles.section, grid && styles.grid).className,
        className,
      )}
      style={{ ...template, ...style }}
    >
      {title ? <h4 {...stylex.props(styles.title)}>{title}</h4> : null}
      {children}
    </section>
  );
}

export interface FormSectionItemProps extends Omit<HTMLAttributes<HTMLDivElement>, "style"> {
  /** 跨列数（收窄到节列数；缺省 1） */
  span?: number;
  children: ReactNode;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

/** 栅格单元（跨列字段以本件包裹；直排节不经本件） */
export function FormSectionItem({
  span = 1,
  style,
  className,
  children,
  ...rest
}: FormSectionItemProps) {
  const column: CSSProperties = span > 1 ? { gridColumn: `span ${span}` } : {};
  return (
    <div
      data-kx-span={span}
      {...rest}
      className={joinClassName(stylex.props(styles.item).className, className)}
      style={{ ...column, ...style }}
    >
      {children}
    </div>
  );
}
