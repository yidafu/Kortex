// 页头基线（路由布局方案 §7.1：全站唯一版式——面包屑由壳层渲染，本件 = 标题行（H1 19/600 +
// 状态 Tag + mono 业务键）+ 描述行（12 muted）+ 右侧操作区；不包卡片；每页恰一个 H1）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { KeyCap, Tag } from "./tag";
import type { TagTone } from "./tag";

const styles = stylex.create({
  head: {
    alignItems: "flex-start",
    display: "flex",
    gap: 16,
    padding: "4px 0 16px",
  },
  main: {
    flex: 1,
    minWidth: 0,
  },
  titleRow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 10,
  },
  title: {
    fontSize: 19,
    fontWeight: 600,
    lineHeight: 1.4,
    margin: 0,
  },
  desc: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 4,
  },
  actions: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 8,
    paddingTop: 2,
  },
});

export interface PageHeaderStatus {
  label: ReactNode;
  tone?: TagTone;
  /** 前置状态点（Tag dot） */
  dot?: boolean;
}

export interface PageHeaderProps {
  title: ReactNode;
  /** 描述行：列表页给集合统计（共 N 条），详情页给关键元信息 */
  desc?: ReactNode;
  /** 标题旁状态徽标（§6 状态色映射；无状态省略） */
  status?: PageHeaderStatus;
  /** 标题旁 mono 业务键（表单键 / 表名 / 业务号等，消费方用 KeyCap） */
  badge?: ReactNode;
  /** 详情页返回钮（onBack 导航由消费方接 router；列表页省略） */
  backLabel?: ReactNode;
  onBack?: () => void;
  /** 右侧操作区：主操作恰 1 个，次操作 ≤3，其余进「更多」菜单（§7.1） */
  actions?: ReactNode;
}

export function PageHeader({
  title,
  desc,
  status,
  badge,
  backLabel,
  onBack,
  actions,
}: PageHeaderProps) {
  return (
    <header {...stylex.props(styles.head)}>
      <div {...stylex.props(styles.main)}>
        <div {...stylex.props(styles.titleRow)}>
          {backLabel !== undefined && onBack !== undefined && (
            <button
              type="button"
              aria-label={typeof backLabel === "string" ? backLabel : "返回"}
              onClick={onBack}
              {...stylex.props(backStyles.back)}
            >
              <span aria-hidden="true" {...stylex.props(backStyles.arrow)}>
                ←
              </span>
              {backLabel}
            </button>
          )}
          <h1 {...stylex.props(styles.title)}>{title}</h1>
          {status !== undefined && (
            <Tag tone={status.tone ?? "muted"} dot={status.dot}>
              {status.label}
            </Tag>
          )}
          {badge !== undefined && <KeyCap>{badge}</KeyCap>}
        </div>
        {desc !== undefined && <div {...stylex.props(styles.desc)}>{desc}</div>}
      </div>
      {actions !== undefined && <div {...stylex.props(styles.actions)}>{actions}</div>}
    </header>
  );
}

const backStyles = stylex.create({
  back: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    gap: 4,
    height: 28,
    paddingInline: 6,
    ":hover": { textDecoration: "underline" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
  },
  arrow: {
    fontSize: 14,
  },
});
