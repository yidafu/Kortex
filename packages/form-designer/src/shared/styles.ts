/**
 * 属性卡 / 面板族共享样式基座（原仓 styles.ts 44 行承接换 token——§2-10-1 shared/styles 行）：
 * panelStyles（面板头 / 头部提示 / 空态，被 PropertyPanel / WidgetPanel 复用）+
 * propertyCardStyles（属性卡同构分组壳：组容器 / 组标题 / 行 / 固定宽标签 / 提示行）。
 * 各组件私有键留在对应组件文件内的局部 stylex.create，经 stylex.props 与基座合并。
 * 消费 packages/ui tokens.css 设计变量（UI 规范 §1 唯一值表；stylex 值一律字面量内联）。
 */

import * as stylex from "@stylexjs/stylex";

export const panelStyles = stylex.create({
  header: {
    alignItems: "baseline",
    color: "var(--kx-fg)",
    display: "flex",
    fontSize: 13,
    fontWeight: 600,
    gap: 8,
    justifyContent: "space-between",
    marginBottom: 10,
  },
  headerHint: {
    color: "var(--kx-fg-muted)",
    fontSize: 11,
    fontWeight: 400,
  },
  empty: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "16px 8px",
  },
});

export const propertyCardStyles = stylex.create({
  group: { marginBottom: 16 },
  groupTitle: { color: "var(--kx-fg-muted)", fontSize: 12, marginBottom: 8 },
  row: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 8,
  },
  label: {
    color: "var(--kx-fg)",
    flex: "none",
    fontSize: 12,
    width: 72,
  },
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 11,
    lineHeight: 1.55,
    marginTop: 4,
  },
});
