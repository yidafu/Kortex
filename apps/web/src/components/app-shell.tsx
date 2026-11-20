import { TopNav, ToastHost, type TopNavSection } from "@kortex/ui";
import { APP_TITLE } from "@kortex/i18n";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useLocation, useNavigate } from "@tanstack/react-router";
import { ActorDialog } from "./actor-dialog";
import { currentActorId } from "../lib/actor";
import { useUnreadCount } from "../pages/messages/api";

const styles = stylex.create({
  shell: {
    backgroundColor: "var(--kx-bg)",
    color: "var(--kx-fg)",
    display: "flex",
    flexDirection: "column",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    lineHeight: 1.55,
    minHeight: "100vh",
  },
  header: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 16,
    height: 48,
    paddingInline: 16,
  },
  brand: {
    alignItems: "center",
    display: "flex",
    gap: 8,
  },
  logo: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary)",
    borderRadius: 6,
    color: "var(--kx-primary-fg)",
    display: "inline-flex",
    fontSize: 12,
    fontWeight: 600,
    height: 24,
    justifyContent: "center",
    width: 24,
  },
  brandName: {
    fontSize: 13,
    fontWeight: 600,
  },
  flex: {
    flex: 1,
  },
  user: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary-soft)",
    borderStyle: "none",
    borderRadius: "50%",
    color: "var(--kx-primary)",
    cursor: "pointer",
    display: "inline-flex",
    fontSize: 12,
    height: 28,
    justifyContent: "center",
    padding: 0,
    width: 28,
  },
  bell: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    display: "inline-flex",
    fontSize: 14,
    height: 28,
    justifyContent: "center",
    padding: 0,
    position: "relative",
    width: 28,
  },
  badge: {
    alignItems: "center",
    backgroundColor: "var(--kx-danger)",
    borderRadius: 999,
    color: "#fff",
    display: "inline-flex",
    fontSize: 10,
    fontWeight: 600,
    height: 14,
    justifyContent: "center",
    lineHeight: 1,
    minWidth: 14,
    padding: "0 3px",
    position: "absolute",
    right: -5,
    top: -5,
  },
  main: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
});

/**
 * 应用骨架（AppShell 顶栏 48px 三分区——UI 规范 §3；壳级导航件 = @kortex/ui TopNav）。
 * 一期启用：执行区 = WB3 发起向导 + WB4 数据查询（切片 C8；工单列表/详情随 WB5）；
 * 设计区 = 业务建模工作台（R14 主入口 · C6）+ 表单清单/画布深链 + 数据表建模器；
 * 管理区 = 字典管理 / 工单类型 / 组件管理（D20 注册表）/ 组织与人员（todo-list 任务 7——
 * 七路由页族）/ SLA 管理（todo-list 任务 8a）/ 分派器目录（列表 → 详情结构，2026-11-16 双页签已拆）
 * / 消息通知（todo-list 任务 9b——六管理页族路由 /messages/*）。
 * 通知中心 = 顶栏铃铛入口（非分区导航）+ 未读角标（unread-count 30s refetchInterval 轮询——
 * 页面隐藏免轮询 = TanStack Query refetchIntervalInBackground false 缺省口径；0 不渲染徽章）。
 */
export function AppShell({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  // 操作人身份（开发档载体——头像点击弹框设置；本地态仅驱动头像字与可访问名，真源 localStorage）
  const [actorId, setActorId] = useState(() => currentActorId());
  const [actorOpen, setActorOpen] = useState(false);
  const inWorkbench = location.pathname.startsWith("/workbench");
  const inAdmin =
    location.pathname.startsWith("/admin") ||
    /^\/messages\/(rules|templates|channels|audit|stats|outbox)/.test(location.pathname);
  const unreadQuery = useUnreadCount();
  const unread = unreadQuery.data?.count ?? 0;
  const sections: TopNavSection[] = [
    {
      key: "exec",
      label: t("nav.exec"),
      current: inWorkbench,
      items: [
        { label: t("nav.exec.woList"), disabled: true },
        { label: t("nav.exec.woCreate"), to: "/workbench/launch" },
        { label: t("nav.exec.dataQuery"), to: "/workbench/data-query" },
        { label: t("nav.exec.todo"), disabled: true },
      ],
    },
    {
      key: "design",
      label: t("nav.design"),
      current: !inWorkbench && !inAdmin,
      groupTitle: t("nav.design.group"),
      items: [
        { label: t("nav.design.workbench"), to: "/design/modeling" },
        { label: t("nav.design.flowForms"), to: "/design/flow-forms" },
        { label: t("nav.design.formCanvas"), to: "/design/forms" },
        { label: t("nav.design.flowCanvas"), disabled: true },
        { label: t("nav.design.tables"), to: "/design/tables" },
      ],
    },
    {
      key: "admin",
      label: t("nav.admin"),
      current: inAdmin,
      groupTitle: t("nav.admin.group"),
      items: [
        { label: t("nav.admin.dicts"), to: "/admin/dicts" },
        { label: t("nav.admin.woTypes"), to: "/admin/wo-types" },
        { label: t("nav.admin.widgets"), to: "/admin/form-widgets" },
        { label: t("nav.admin.org"), to: "/admin/org" },
        { label: t("nav.admin.sla"), to: "/admin/sla" },
        { label: t("nav.admin.dispatchers"), to: "/admin/dispatch/dispatchers" },
        { label: t("nav.admin.messages"), to: "/messages/rules" },
      ],
    },
  ];
  return (
    <div {...stylex.props(styles.shell)}>
      <header {...stylex.props(styles.header)}>
        <div {...stylex.props(styles.brand)}>
          <span {...stylex.props(styles.logo)}>K2</span>
          <span {...stylex.props(styles.brandName)}>{t(APP_TITLE)}</span>
        </div>
        <TopNav sections={sections} onNavigate={(to) => void navigate({ to })} />
        <span {...stylex.props(styles.flex)} />
        <button
          type="button"
          {...stylex.props(styles.bell)}
          aria-label={t("shell.messages.open")}
          title={t("shell.messages.open")}
          onClick={() => void navigate({ to: "/messages" })}
        >
          <span aria-hidden="true">🔔</span>
          {unread > 0 && (
            <span {...stylex.props(styles.badge)} aria-hidden="true">
              {unread > 99 ? "99+" : unread}
            </span>
          )}
        </button>
        <button
          type="button"
          {...stylex.props(styles.user)}
          aria-label={t("shell.actor.open", { id: actorId })}
          title={actorId}
          onClick={() => setActorOpen(true)}
        >
          {actorId.slice(0, 1).toUpperCase()}
        </button>
        {actorOpen && (
          <ActorDialog
            onClose={() => {
              setActorOpen(false);
              setActorId(currentActorId());
            }}
          />
        )}
      </header>
      <main {...stylex.props(styles.main)}>{children}</main>
      <ToastHost />
    </div>
  );
}
