import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { pageStyles } from "./page-styles";

// 页头面包屑条（消息通知页族共享——SLA 页族 crumbbar 口径）。
export function CrumbBar({ segment, current }: { segment: ReactNode; current: ReactNode }) {
  return (
    <div {...stylex.props(pageStyles.crumbbar)}>
      <span {...stylex.props(pageStyles.crumb)}>{segment} / </span>
      <span {...stylex.props(pageStyles.crumbCurrent)}>{current}</span>
    </div>
  );
}
