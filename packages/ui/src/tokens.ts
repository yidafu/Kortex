// 布局常量四组（UI 规范 §8 双轨 token：字号/间距/尺寸/圆角 = TS 常量；色/影/字体栈不进 TS——
// 唯一出处 tokens.css CSS 变量。两处字面值互不越界）。
// 值出处 = UI风格与布局规范.md §1.4–§1.6 + §4 P3/P3 变体栏宽档。
// ★ 实证口径（2026-11-13）：StyleX babel 对 stylex.create 内的跨文件常量导入只认 *.stylex 主题文件，
//   组件内样式一律以字面值内联（值 = 本表镜像，评审对照核对漂移）；本表供消费方 JS 侧取值
//   （如 Split asideWidth、工作台栏宽档）与值表文档化，不进 stylex.create。

/** 字号阶（§1.4：基线 13/1.55；下限 12） */
export const typo = {
  /** 标签/辅助 */
  label: 12,
  /** 密集表格与次级控件 */
  dense: 12.5,
  /** 正文基线 */
  body: 13,
  /** 区块标题 */
  section: 14,
  /** 次级页题 */
  subtitle: 16,
  /** 页题 H1 */
  title: 19,
} as const;

/** 间距阶（§1.5：4px 基数网格；gutter=栏间 16；页面左右边距 24） */
export const spacing = {
  xs: 4,
  sm: 8,
  md: 12,
  lg: 16,
  xl: 20,
  xxl: 24,
  /** 栏间沟（§5 约束 3） */
  gutter: 16,
  /** 页面左右边距 */
  pageMargin: 24,
} as const;

/** 控件与结构尺寸（§1.5 + §4 设计器三栏档） */
export const size = {
  /** 标准控件高 */
  controlMd: 32,
  /** 紧凑控件高（表格内联与工具条） */
  controlSm: 28,
  /** 设计器工具条 */
  toolbar: 40,
  /** 顶栏固定高 */
  topbar: 48,
  /** 表格行高下限（单行） */
  rowMin: 36,
  /** 行内双行文本行高 */
  rowDouble: 44,
  /** 密集数据查询行高 */
  rowDense: 32,
  /** 随文内联图标 */
  iconInline: 14,
  /** 按钮/导航/状态位图标 */
  iconStd: 16,
  /** P3 左栏（组件/资产面板） */
  designerLeft: 216,
  /** P3 右栏（属性/绑定编辑） */
  designerRight: 296,
  /** P3 右栏加宽（绑定编辑视图） */
  designerRightWide: 330,
  /** P3 变体工作台右栏（就绪检查/上下文） */
  workbenchAside: 296,
  /** 会话上下文条高（R14-i） */
  sessionBar: 38,
  /** 左侧二级导航展开宽（路由布局方案 §2.1；折叠 48） */
  sideNav: 216,
  /** 左侧二级导航折叠宽 */
  sideNavCollapsed: 48,
  /** 面包屑行高 */
  breadcrumb: 32,
  /** 详情右栏宽（模板 B；L2b 区间 280–360 收口值） */
  detailRail: 320,
} as const;

/** 圆角四档（§1.6：控件 6 / 卡片 10 / 浮层 12 / 药丸 999） */
export const radius = {
  control: 6,
  card: 10,
  pop: 12,
  pill: 999,
} as const;
