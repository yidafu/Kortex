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
  /* ---------- 面板三段（§2-10：面板头常驻 + 身份行 + 滚动卡区；§2-10 落码批 T0.4/T0.5） ---------- */
  /** 面板根 = 属性卡壳（属性轨 flex:1 段——surface + 1px border + 圆角 10，内 overflow 收口） */
  root: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    minHeight: 0,
    minWidth: 0,
    overflow: "hidden",
  },
  /** 面板头（常驻段）：字段身份 + 全部展开/收起 */
  headerRow: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 8,
    padding: "10px 12px 4px",
  },
  /** 字段名（14/600，省略号——长名截断 title 承载全文） */
  panelTitle: {
    color: "var(--kx-fg)",
    flex: "1 1 0%",
    fontSize: 14,
    fontWeight: 600,
    minWidth: 0,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "pre",
  },
  /** 身份行：dataTypeLabel · field.key · 表.列（绑定缺省段缺省不显示；title 承载全文） */
  identity: {
    color: "var(--kx-fg-muted)",
    flexShrink: 0,
    fontSize: 11,
    lineHeight: 1.5,
    overflow: "hidden",
    padding: "0 12px 8px",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  /** 滚动卡区（flex:1 段——data-kx-property-scroll 锚；节间距 12） */
  body: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    overflowY: "auto",
    overscrollBehavior: "contain",
    padding: "4px 12px 12px",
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
  /* ---------- 分节卡壳（§2-10 T1.4：13 稿卡壳视觉——surface/border/圆角 10/头高 32/body padding 10；
   * 节间距由面板滚动容器 gap 12 承载，section 覆写 group 的 marginBottom:16） ---------- */
  section: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    marginBottom: 0,
    minWidth: 0,
  },
  sectionChevron: { color: "var(--kx-fg-muted)", flex: "none", fontSize: 10 },
  sectionTitle: { color: "var(--kx-fg)", flex: "none", fontSize: 12.5, fontWeight: 600 },
  /** 折叠头摘要（右对齐省略号——折叠自证不藏配置；danger = 未绑定红字） */
  sectionSummary: {
    color: "var(--kx-fg-muted)",
    flex: "1 1 0%",
    fontSize: 11,
    minWidth: 0,
    overflow: "hidden",
    textAlign: "right",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  sectionSummaryDanger: { color: "var(--kx-danger)" },
  sectionBody: { minWidth: 0, padding: "0 10px 10px" },
});
