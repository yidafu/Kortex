// 行动作容器（表格行 / 可选行内操作钮的包裹件）：阻断点击与按键冒泡到行体的行导航 / 行选中——
// 「行导航与行动作并存」纪律的单点。交互元素统一走 @kortex/ui 后，页面不再手写
// stopPropagation 包裹层（守卫：可点击静态元素只允许本包内部）。
import * as stylex from "@stylexjs/stylex";
import type { CSSProperties, HTMLAttributes, ReactNode } from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  actions: {
    alignItems: "center",
    display: "inline-flex",
    gap: 4,
  },
});

export interface RowActionsProps extends Omit<HTMLAttributes<HTMLSpanElement>, "style"> {
  children: ReactNode;
  /** 行内尺寸/边距微调（栅格列位 / 间距） */
  style?: CSSProperties;
}

export function RowActions({ children, className, style, ...rest }: RowActionsProps) {
  return (
    <span
      onClick={(event) => event.stopPropagation()}
      onKeyDown={(event) => event.stopPropagation()}
      {...rest}
      className={joinClassName(stylex.props(styles.actions).className, className)}
      style={style}
    >
      {children}
    </span>
  );
}
