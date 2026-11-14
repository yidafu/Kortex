import { Tabs } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { DictsPane } from "./dicts-pane";
import { WoTypesPane } from "./wotypes-pane";

// 字典与工单类型管理页（管理区首项——AppShell nav.admin.dicts；C6 挂账清偿）：
// 单页 Tabs 两页签（字典管理 / 工单类型管理）；建模工作台深链（?from=modeling）
// 显示会话上下文条（照 /design/tables 先例——会话第①步类型配置的资产维护落点）。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  crumbbar: {
    alignItems: "center",
    display: "flex",
    gap: 10,
    padding: "8px 24px 0",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  sessionStrip: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12,
    gap: 10,
    height: 38,
    marginTop: 6,
    paddingInline: 24,
  },
  sessionCurrent: {
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
  tabsbar: {
    backgroundColor: "var(--kx-surface)",
    display: "flex",
    paddingInline: 24,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "16px 24px 8px",
  },
});

export function AdminMetaPage() {
  const { t } = useTranslation();
  const [tab, setTab] = useState<string>("dicts");
  const fromSession =
    typeof URLSearchParams !== "undefined" &&
    new URLSearchParams(typeof window !== "undefined" ? window.location.search : "").get("from") ===
      "modeling";

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>
          {fromSession ? "设计 / 业务建模会话 / " : "管理 / "}
        </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("nav.admin.dicts")}</span>
      </div>
      {fromSession && (
        <div {...stylex.props(styles.sessionStrip)} aria-label="建模会话上下文">
          <span {...stylex.props(styles.sessionCurrent)}>①类型配置（本页）</span>
          <span>›</span>
          <span>②表结构</span>
          <span>›</span>
          <span>③表单</span>
          <span>›</span>
          <span>④流程与绑定</span>
          <span>›</span>
          <span>⑤发布</span>
        </div>
      )}
      <div {...stylex.props(styles.tabsbar)}>
        <Tabs
          tabs={[
            { key: "dicts", label: t("adminMeta.tabDicts") },
            { key: "wotypes", label: t("adminMeta.tabWoTypes") },
          ]}
          activeKey={tab}
          onChange={setTab}
          ariaLabel={t("nav.admin.dicts")}
        />
      </div>
      <div {...stylex.props(styles.panel)}>{tab === "dicts" ? <DictsPane /> : <WoTypesPane />}</div>
    </div>
  );
}
