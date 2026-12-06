import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

export { RowActions } from "@kortex/ui";

// 系统管理页族内部共享骨架（路由布局方案模板 A/B/C 落面——本目录页族共用，非公共 API）。
// 页面容器（padding/maxWidth/面包屑）由壳层 ZoneLayout 承担（路由 staticData 唯一数据源，
// 页面禁止手写 crumb——§7.2 禁则）；本件只补卡片卡、描述字段网格与局部样式。
export const adminStyles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  content: {
    flex: 1,
    minHeight: 0,
  },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
  muted: { color: "var(--kx-fg-muted)" },
  mono: { fontFamily: "var(--kx-font-mono)" },
  nameCell: { fontWeight: 500 },
  badgeRow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 4,
  },
  descGrid: {
    display: "grid",
    gap: "10px 16px",
    gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "minmax(0, 1fr)",
    },
  },
  descLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  descValue: {
    fontSize: 13,
    marginTop: 2,
    minWidth: 0,
    overflowWrap: "anywhere",
  },
  footer: {
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
  },
});

/** 表格/内容卡（模板 A 表格卡——FilterBar 已自带卡片，本件只包表格与只读块） */
export function AdminCard(props: { children: ReactNode; ariaLabel?: string }) {
  return (
    <section aria-label={props.ariaLabel} {...stylex.props(adminStyles.card)}>
      {props.children}
    </section>
  );
}

/** 描述列表字段（模板 B：字段名 muted 12 / 值 13；空值「—」由调用方给） */
export function DescItem(props: { label: string; children: ReactNode; mono?: boolean }) {
  return (
    <div>
      <div {...stylex.props(adminStyles.descLabel)}>{props.label}</div>
      <div {...stylex.props(adminStyles.descValue, props.mono === true && adminStyles.mono)}>
        {props.children}
      </div>
    </div>
  );
}

/**
 * E2E 测试数据放行开关（路由布局方案 §1.6/§10-8：列表默认隐藏 e2e- 命名空间；
 * ?showE2E=1 显式放行——showE2E 不进 validateSearch（非页面主状态），原始查询串直读）。
 */
export function showE2eFromUrl(): boolean {
  if (typeof window === "undefined" || typeof URLSearchParams === "undefined") return false;
  return new URLSearchParams(window.location.search).get("showE2E") === "1";
}
