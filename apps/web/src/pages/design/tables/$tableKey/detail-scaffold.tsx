// 数据表详情统一页头 + 页签脚手架（路由布局方案 §5.2 模板 B / §6.2：同一资源唯一详情 URL，
// 结构 / 变更方案 / DDL 台账 = 子路由页签；数据 GET /tables/{tableName}——tables/api.ts 既有 client）。
// 三个现有页（modeling/plans/logs）各自套本件并删手写面包屑/页头，主体内容零变化。
import { PageHeader, RouteTabs } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import type { ReactNode } from "react";
import { useNavigate } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { useTable, type TableDef } from "../api";
import { ensureDesignStrings } from "../../strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
});

export type TableDetailTab = "structure" | "plans" | "ddl-logs";

/** 状态词表 → PageHeader status 位（DRAFT draft / ACTIVE success / ARCHIVED muted） */
function statusOf(
  status: TableDef["status"],
  t: (key: string) => string,
): { label: string; tone: "draft" | "success" | "muted" } {
  if (status === "ACTIVE") return { label: t("tables.statusActive"), tone: "success" };
  if (status === "ARCHIVED") return { label: t("tables.statusArchived"), tone: "muted" };
  return { label: t("tables.statusDraft"), tone: "draft" };
}

export interface TableDetailScaffoldProps {
  tableKey: string;
  /** 当前页签（由挂载页声明——结构 = plain 路由 /plans /ddl-logs 为子路由） */
  active: TableDetailTab;
  children: ReactNode;
}

export function TableDetailScaffold({ tableKey, active, children }: TableDetailScaffoldProps) {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { data: def } = useTable(tableKey);
  const st = def !== null && def !== undefined ? statusOf(def.status, t) : undefined;

  const tabs = [
    {
      key: "structure",
      label: t("design.tables.tabStructure"),
      to: `/design/tables/${tableKey}`,
    },
    {
      key: "plans",
      label: t("design.tables.tabPlans"),
      to: `/design/tables/${tableKey}/plans`,
    },
    {
      key: "ddl-logs",
      label: t("tables.tabLogs"),
      to: `/design/tables/${tableKey}/ddl-logs`,
    },
  ];

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={def?.displayName ?? tableKey}
        badge={tableKey}
        status={st !== undefined ? { label: st.label, tone: st.tone } : undefined}
        desc={
          def !== null && def !== undefined
            ? `${t("tables.colRole")}: ${def.role} · ${t("tables.colVersion")}: v${def.currentStructureVersion} · ${t("tables.colOwner")}: ${def.ownerFormKey ?? "—"}`
            : undefined
        }
        backLabel={t("tables.backToList")}
        onBack={() => {
          void navigate({ to: "/design/tables" });
        }}
      />
      <RouteTabs
        tabs={tabs}
        activeKey={active}
        onNavigate={(to) => {
          void navigate({ href: to });
        }}
        ariaLabel={t("tables.title")}
      />
      {children}
    </div>
  );
}
