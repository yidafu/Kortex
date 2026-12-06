// 详情双栏基线（路由布局方案 §5.2 模板 B：主内容 minmax(0,1fr) + 右栏 320（摘要/时间线/操作）；
// <1280 单列降级。无右栏内容时退回 L1——不为「有右栏」硬塞）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  grid: {
    alignItems: "start",
    display: "grid",
    gap: 16,
    gridTemplateColumns: "minmax(0, 1fr) 320px",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "minmax(0, 1fr)",
    },
  },
  cell: {
    minWidth: 0,
  },
});

export function DetailGrid({ rail, children }: { rail?: ReactNode; children: ReactNode }) {
  if (rail === undefined) {
    return <>{children}</>;
  }
  return (
    <div {...stylex.props(styles.grid)}>
      <div {...stylex.props(styles.cell)}>{children}</div>
      <div {...stylex.props(styles.cell)}>{rail}</div>
    </div>
  );
}
