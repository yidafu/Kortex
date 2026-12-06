// 工具行基线（路由布局方案 §5.1：表格卡内工具行——左 = 页签谓词（全部/待我/我发起/超期，
// 是筛选谓词不是路由），右 = 批量/列设置/导出等工具位）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  row: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 8,
    minHeight: 40,
    padding: "8px 14px",
  },
  right: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 8,
    marginLeft: "auto",
  },
});

export function ToolbarRow({ left, right }: { left?: ReactNode; right?: ReactNode }) {
  return (
    <div {...stylex.props(styles.row)}>
      {left}
      {right !== undefined && <div {...stylex.props(styles.right)}>{right}</div>}
    </div>
  );
}
