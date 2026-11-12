import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { TABLES_TITLE } from "@kortex/i18n";
import { CreateTableDialog } from "./create-table-form";
import { ListPane, LogsPane, ModelingPane, PlansPane } from "./panes";
import { useTables } from "./api";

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
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 4,
    paddingInline: 24,
  },
  tab: {
    backgroundColor: "transparent",
    borderBottom: "2px solid transparent",
    borderStyle: "none",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    marginBottom: -1,
    padding: "7px 12px 6px",
  },
  tabActive: {
    borderBottomColor: "var(--kx-primary)",
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    padding: "16px 24px 8px",
  },
});

type TabKey = "list" | "modeling" | "plans" | "logs";

/**
 * 数据表建模器（R6 表结构先行——独立资产页 + 会话深链兼容双形态，UI 稿第 15 稿蓝本）：
 * 独立到达（navdrop 入口）；工作台向导第②步深链（?from=modeling）时显示会话上下文条
 * （步骤条迷你态 current=②——工作台 C6 落地前仅识别参数形态）。
 */
export function TablesModelingPage() {
  const { t } = useTranslation();
  const [tab, setTab] = useState<TabKey>("list");
  const [activeTable, setActiveTable] = useState<string | null>(null);
  const [activePlan, setActivePlan] = useState<number | null>(null);
  const [creating, setCreating] = useState(false);
  const fromSession =
    typeof URLSearchParams !== "undefined" &&
    new URLSearchParams(typeof window !== "undefined" ? window.location.search : "").get("from") ===
      "modeling";
  useTables(); // 页面级预热（表清单为建模画布/方案面的数据底座）

  const tabs: Array<{ key: TabKey; label: string }> = [
    { key: "list", label: t("tables.tabList") },
    { key: "modeling", label: t("tables.tabModeling") },
    { key: "plans", label: t("tables.tabPlans") },
    { key: "logs", label: t("tables.tabLogs") },
  ];

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>
          {fromSession ? "设计 / 业务建模会话 / " : "设计 / "}
        </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t(TABLES_TITLE)}</span>
      </div>
      {fromSession && (
        <div {...stylex.props(styles.sessionStrip)} aria-label="建模会话上下文">
          <span>①类型 ✓</span>
          <span>›</span>
          <span {...stylex.props(styles.sessionCurrent)}>{t("tables.sessionStep")}</span>
          <span>›</span>
          <span>③表单</span>
          <span>›</span>
          <span>④流程与绑定</span>
          <span>›</span>
          <span>⑤发布</span>
        </div>
      )}
      <nav {...stylex.props(styles.tabsbar)} role="tablist" aria-label="数据表建模器视图">
        {tabs.map((item) => (
          <button
            key={item.key}
            type="button"
            role="tab"
            aria-selected={tab === item.key}
            {...stylex.props(styles.tab, tab === item.key && styles.tabActive)}
            onClick={() => {
              setTab(item.key);
              if (item.key === "modeling" && activeTable === null) {
                setActiveTable("kx_work_order");
              }
            }}
          >
            {item.label}
          </button>
        ))}
      </nav>
      <div {...stylex.props(styles.panel)}>
        {tab === "list" && (
          <ListPane
            onModeling={(name) => {
              setActiveTable(name);
              setTab("modeling");
            }}
            onCreate={() => {
              setCreating(true);
            }}
          />
        )}
        {tab === "modeling" && activeTable !== null && (
          <ModelingPane
            tableName={activeTable}
            onSelect={(name) => {
              setActiveTable(name);
            }}
            onGenerate={(name) => {
              void name;
              setTab("plans");
            }}
          />
        )}
        {tab === "plans" && (
          <PlansPane
            activePlan={activePlan}
            onSelect={(id) => {
              setActivePlan(id);
            }}
          />
        )}
        {tab === "logs" && <LogsPane />}
      </div>
      {creating && (
        <CreateTableDialog
          onClose={() => {
            setCreating(false);
          }}
        />
      )}
    </div>
  );
}
