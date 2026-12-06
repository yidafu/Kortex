// 七步工作台步骤骨架（R15 §11.2——设计稿 data-proto 统一口径「三栏 240/1fr/320」，
// 实装左 260 / 中 1fr / 右 320，缺省值可覆写）。页面级不滚：滚动权下放各栏——
// 左/右栏（资产/详情）各自 overflowY auto，中区主内容滚动 + centerFooter 动作条 pinned 常驻
// （步②保存表组 / 步⑤保存绑定 / 步⑥保存分派不随内容滚走）。
// UI 规范合规：§5 L2（侧栏固定 px + 主区 minmax(0,1fr) 弹性）；P3 变体原型级三栏例外（§4）；
// 左栏缺省 = 左右双栏形态（步④ 画布满幅 + 右侧栏，2026-12-05）；右栏缺省 = 单栏。
// 一期不做折叠钮（向导形态栏内容少——规范 §4 P3 折叠约定的偏离随重出注记）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode, Ref } from "react";

const styles = stylex.create({
  root: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    minWidth: 0,
  },
  bannerRow: { display: "flex", flexDirection: "column", flexShrink: 0, gap: 8 },
  columns: {
    display: "flex",
    flex: "1 1 0%",
    gap: 16,
    minHeight: 0,
    minWidth: 0,
  },
  rail: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    minWidth: 0,
    overflowY: "auto",
  },
  leftRail: { flex: "0 0 280px", "@media (max-width: 1279px)": { flexBasis: 240 } },
  rightRail: { flex: "0 0 320px", "@media (max-width: 1279px)": { flexBasis: 296 } },
  centerCol: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    minHeight: 0,
    minWidth: 0,
  },
  centerScroll: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    minWidth: 0,
    overflowY: "auto",
  },
  centerFooter: { flexShrink: 0 },
});

export function StepScaffold({
  banner,
  left,
  center,
  centerFooter,
  right,
  rightRef,
}: {
  /** 步骤级横幅（未就绪 / 冲突 / 保存错误）——pinned 在三栏之上，不随内容滚走 */
  banner?: ReactNode;
  /** 左栏：资产 / 导航（固定宽，独立滚动；缺省 = 左右双栏形态——步④ 画布 + 侧栏） */
  left?: ReactNode;
  /** 中区：主内容（独立滚动） */
  center: ReactNode;
  /** 中区底部动作条——pinned 在中区滚动区之下，常驻可见 */
  centerFooter?: ReactNode;
  /** 右栏：详情 / 属性（固定宽，独立滚动；缺省 = 双栏形态） */
  right?: ReactNode;
  /** 右栏滚动容器引用（步内「选中必见」类滚动联动） */
  rightRef?: Ref<HTMLDivElement>;
}) {
  return (
    <div {...stylex.props(styles.root)}>
      {banner !== undefined && <div {...stylex.props(styles.bannerRow)}>{banner}</div>}
      <div {...stylex.props(styles.columns)}>
        {left !== undefined && <div {...stylex.props(styles.rail, styles.leftRail)}>{left}</div>}
        <div {...stylex.props(styles.centerCol)}>
          <div {...stylex.props(styles.centerScroll)}>{center}</div>
          {centerFooter !== undefined && (
            <div {...stylex.props(styles.centerFooter)}>{centerFooter}</div>
          )}
        </div>
        {right !== undefined && (
          <div ref={rightRef} {...stylex.props(styles.rail, styles.rightRail)}>
            {right}
          </div>
        )}
      </div>
    </div>
  );
}
