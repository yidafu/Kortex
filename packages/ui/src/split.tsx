// 分栏基线（UI 规范 §5 约束 2：固定侧栏 px + 弹性栏一律 minmax(0,…)；侧栏必可折叠——折叠态
// 由调用方持有（§5 约束 4 状态记忆进用户偏好，一期页面态）。消费位：设计器 ModelingSplit、
// P3 变体工作台右栏就绪检查等。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  row: {
    alignItems: "stretch",
    display: "flex",
    gap: 16,
    minWidth: 0,
  },
  rowFill: {
    height: "100%",
    minHeight: 0,
  },
  main: {
    display: "flex",
    flexDirection: "column",
    flex: "1 1 0%",
    minWidth: 0,
    minHeight: 0,
  },
  aside: {
    display: "flex",
    flexDirection: "column",
    flexShrink: 0,
    minWidth: 0,
  },
  asideFill: {
    height: "100%",
    minHeight: 0,
  },
  asideHidden: { display: "none" },
});

export interface SplitProps {
  /** 弹性主区（恒 minmax 语义——flex:1 1 0% + min-width:0） */
  main: ReactNode;
  /** 固定侧栏内容 */
  aside: ReactNode;
  /** 侧栏方位（L2a 左栏 / L2b 右栏——§5） */
  asideSide?: "left" | "right";
  /** 侧栏宽 px（区间 240–360，§5 判据行） */
  asideWidth: number;
  /** 折叠态（完全收起——§5 约束 4） */
  asideCollapsed?: boolean;
  /**
   * 满高态（opt-in——设计器画布轨等「页面不出滚动条、两栏各自内滚」场景）：
   * 行 height:100% + minHeight:0，侧栏同步满高，供内层 flex:1 / overflow 生效。
   * 默认 false——组织页等既有消费位行为零变化（高度链回填只落在显式传 fill 的挂载点）。
   */
  fill?: boolean;
}

export function Split({
  main,
  aside,
  asideSide = "right",
  asideWidth,
  asideCollapsed = false,
  fill = false,
}: SplitProps) {
  const asideNode = (
    <aside
      {...stylex.props(
        styles.aside,
        fill && styles.asideFill,
        asideCollapsed && styles.asideHidden,
      )}
      style={{ width: asideCollapsed ? 0 : asideWidth }}
    >
      {aside}
    </aside>
  );
  return (
    <div {...stylex.props(styles.row, fill && styles.rowFill)}>
      {asideSide === "left" && asideNode}
      <div {...stylex.props(styles.main)}>{main}</div>
      {asideSide === "right" && asideNode}
    </div>
  );
}
