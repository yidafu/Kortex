/**
 * 内置 widget 的布局样式（仅排布——色 / 字号 / 间距阶一律取 token）。控件视觉基线
 * 由 @kortex/ui 原语承载（2026-12-06 基础组件单源裁定：form-runtime 直接消费 ui，
 * 不再是零样式的 headless 语义 DOM），本文件只承担原语之间的排布关系。
 */

import * as stylex from "@stylexjs/stylex";

export const widgetStyles = stylex.create({
  /** 纵向排布（提示行跟在控件后） */
  column: {
    display: "flex",
    flexDirection: "column",
    gap: 4,
  },
  /** 横向排布（坐标文案 + 操作钮） */
  row: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
  },
  /** 复选清单 / 面板容器 */
  group: {
    display: "flex",
    flexDirection: "column",
    gap: 6,
    minWidth: 0,
  },
  /** 级联下拉逐级并排 */
  cascade: {
    display: "flex",
    flexWrap: "wrap",
    gap: 6,
  },
  /** 树形面板行 */
  treeRow: {
    alignItems: "center",
    display: "flex",
    gap: 4,
  },
  /** 附件清单 */
  fileList: {
    display: "flex",
    flexDirection: "column",
    gap: 4,
    listStyle: "none",
    margin: 0,
    padding: 0,
  },
  fileItem: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    justifyContent: "space-between",
  },
  /** 子表操作条 */
  subtableOps: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginTop: 8,
  },
  subtable: {
    display: "flex",
    flexDirection: "column",
  },
  /** 坐标手输的「名称 + 输入」对 */
  geoField: {
    display: "flex",
    flexDirection: "column",
    gap: 4,
  },
  /** 隐藏的原生文件选择位（经按钮程序化唤起） */
  hidden: {
    display: "none",
  },
  /** 行内错误文案（role=alert 的 12px danger） */
  error: {
    color: "var(--kx-danger)",
    fontSize: 12,
  },
});
