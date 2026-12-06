// 可选中行基线（UI 规范 §7 清单行项：hover 浅底，选中 = primary-soft 底 + 主色字；主从清单左列、
// 树节点、chip、可选卡片、矩阵单元等「button 承载行选中语义」的统一载体——页面不得手写裸 button 行项）。
// 形态三档：plain（缺省，透明底通栏行）/ card（描边卡片，选中 = 主色描边 + 1px 环）/
// chip（药丸标签，按内容收宽）。原生属性全透传（aria-label / title / aria-expanded 等）。
// 缺省渲染原生 button（键盘/焦点语义零成本）；containsInteractive = 行内含操作钮等交互子元素时
// 降级为 div[role=button]（原生 button 不可嵌套 button），组件自带 tabIndex 与 Enter/Space 激活。
import * as stylex from "@stylexjs/stylex";
import type {
  ButtonHTMLAttributes,
  CSSProperties,
  HTMLAttributes,
  KeyboardEvent,
  MouseEventHandler,
} from "react";
import { joinClassName } from "./class-name";

export type ListRowVariant = "plain" | "card" | "chip";

const styles = stylex.create({
  base: {
    alignItems: "center",
    appearance: "none",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontFamily: "inherit",
    fontSize: "inherit",
    fontWeight: "inherit",
    gap: 8,
    justifyContent: "flex-start",
    textAlign: "left",
    width: "100%",
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
  },
  row: { padding: "6px 10px" },
  selected: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    ":hover": { backgroundColor: "var(--kx-primary-soft)" },
  },
  disabled: {
    color: "var(--kx-fg-muted)",
    cursor: "default",
    opacity: 0.55,
  },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    padding: "10px 12px",
    ":hover": { backgroundColor: "var(--kx-surface)", borderColor: "var(--kx-primary)" },
  },
  cardSelected: {
    borderColor: "var(--kx-primary)",
    boxShadow: "0 0 0 1px var(--kx-primary)",
  },
  cardDisabled: {
    backgroundColor: "var(--kx-surface-2)",
    color: "var(--kx-fg-muted)",
    cursor: "default",
    ":hover": { backgroundColor: "var(--kx-surface-2)", borderColor: "var(--kx-border)" },
  },
  chip: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 999,
    color: "var(--kx-fg)",
    fontSize: 12,
    padding: "2px 8px",
    width: "auto",
    ":hover": { backgroundColor: "var(--kx-border)" },
  },
  chipSelected: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    ":hover": { backgroundColor: "var(--kx-primary-soft)" },
  },
});

/** 每级缩进 16px（树节点行 depth 0 基） */
const INDENT_STEP = 16;

export interface ListRowProps extends Omit<ButtonHTMLAttributes<HTMLButtonElement>, "style"> {
  /** 选中态（当前项） */
  selected?: boolean;
  variant?: ListRowVariant;
  /** 树层级深度（0 基；>0 按 16px/级缩进） */
  depth?: number;
  /** 行内含操作钮等交互子元素：降级为 div[role=button]（原生 button 不可嵌套 button） */
  containsInteractive?: boolean;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
}

export function ListRow({
  selected = false,
  variant = "plain",
  depth = 0,
  containsInteractive = false,
  disabled = false,
  style,
  className,
  onClick,
  onKeyDown,
  type: _type,
  ...rest
}: ListRowProps) {
  const cls = joinClassName(
    stylex.props(
      styles.base,
      variant === "card" ? styles.card : variant === "chip" ? styles.chip : styles.row,
      selected &&
        (variant === "card"
          ? styles.cardSelected
          : variant === "chip"
            ? styles.chipSelected
            : styles.selected),
      disabled && (variant === "card" ? styles.cardDisabled : styles.disabled),
    ).className,
    className,
  );
  const mergedStyle: CSSProperties = {
    ...(depth > 0 ? { paddingInlineStart: 10 + depth * INDENT_STEP } : {}),
    ...style,
  };
  const state = { "aria-pressed": selected, "data-selected": selected ? "" : undefined };
  if (!containsInteractive) {
    return (
      <button
        type="button"
        disabled={disabled}
        onClick={onClick}
        onKeyDown={onKeyDown}
        {...state}
        {...rest}
        className={cls}
        style={mergedStyle}
      />
    );
  }
  const rowKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    onKeyDown?.(event as unknown as KeyboardEvent<HTMLButtonElement>);
    // 仅行体自身的按键触发激活：行内操作钮上的 Enter/Space 归按钮自身，不冒泡为行激活
    if (event.defaultPrevented || event.target !== event.currentTarget || disabled) return;
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      onClick?.(event as unknown as Parameters<NonNullable<typeof onClick>>[0]);
    }
  };
  return (
    <div
      role="button"
      tabIndex={disabled ? -1 : 0}
      aria-disabled={disabled || undefined}
      onClick={
        disabled ? undefined : (onClick as unknown as MouseEventHandler<HTMLDivElement> | undefined)
      }
      onKeyDown={rowKeyDown}
      {...state}
      {...(rest as unknown as HTMLAttributes<HTMLDivElement>)}
      className={cls}
      style={mergedStyle}
    />
  );
}
