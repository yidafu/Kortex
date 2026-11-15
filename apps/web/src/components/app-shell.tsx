import { TopNav, ToastHost, type TopNavSection } from "@kortex/ui";
import { APP_TITLE } from "@kortex/i18n";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useLocation, useNavigate } from "@tanstack/react-router";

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
    borderRadius: "50%",
    color: "var(--kx-primary)",
    display: "inline-flex",
    fontSize: 12,
    height: 28,
    justifyContent: "center",
    width: 28,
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
 * 管理区首项 = 字典与工单类型（C6 挂账清偿；组织与人员随二期）。
 */
export function AppShell({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const inWorkbench = location.pathname.startsWith("/workbench");
  const inAdmin = location.pathname.startsWith("/admin");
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
        { label: t("nav.admin.dispatchers"), to: "/admin/dispatch/dispatchers" },
        { label: t("nav.admin.org"), disabled: true },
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
        <span {...stylex.props(styles.user)} aria-label="用户（占位）">
          用
        </span>
      </header>
      <main {...stylex.props(styles.main)}>{children}</main>
      <ToastHost />
    </div>
  );
}
