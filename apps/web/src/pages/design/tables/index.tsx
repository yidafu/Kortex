// 表清单列表页（P1 列表原型——路由布局方案 §5.1 模板 A + §6.2：页头/筛选卡/表格卡统一骨架；
// R6 表结构先行——模块入口）。筛选（状态/漂移/关键词）服务端下推 + 分页进 URL
// （listSearch 槽位）；E2E 命名空间默认隐藏（?showE2E=1 放行）。
// 建模画布 / 方案与审核 / DDL 台账 = 按 tableKey 的详情页签子路由（详情页头统一 detail-scaffold）；
// 工作台向导第②步深链（?from=modeling）时显示会话上下文条（步骤条迷你态 current=②）。
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  KeyCap,
  PageHeader,
  Pagination,
  Panel,
  Select,
  Tag,
} from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useNavigate, useSearch } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { fmtDateTime, isE2eName } from "../../../lib/fmt";
import { StatusChip } from "./status-chips";
import { useTableMutations, useTablesPage, type TableEntry } from "./api";
import { ensureDesignStrings } from "../strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  tableCard: { borderRadius: 10, padding: 0 },
  paginationRow: { marginTop: 10, paddingInline: 14, paddingBottom: 12 },
  sessionStrip: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    fontSize: 12,
    gap: 10,
    padding: "8px 14px",
  },
  sessionCurrent: { color: "var(--kx-primary)", fontWeight: 500 },
  statusCell: { display: "flex", gap: 4, flexWrap: "wrap" },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "6px 8px",
  },
});

/** drift 词表 → 中文 + tone（NOT_CHECKED muted / CONSISTENT success / DRIFT_DETECTED danger） */
function DriftTag({ drift }: { drift: string }) {
  const { t } = useTranslation();
  if (drift === "CONSISTENT") {
    return (
      <Tag tone="success" dot>
        {t("design.tables.driftConsistent")}
      </Tag>
    );
  }
  if (drift === "DRIFT_DETECTED") {
    return (
      <Tag tone="danger" dot>
        {t("design.tables.driftDetected")}
      </Tag>
    );
  }
  return <Tag tone="muted">{t("design.tables.driftNotChecked")}</Tag>;
}

export function TablesListPage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  // URL 状态（§3.4）：listSearch 槽位读——status / keyword / page / size；
  // driftStatus 契约参数落 predicate URL 槽位（validateSearch 无 drift 位——C1 接线报告项）
  const search = useSearch({ from: "/design/tables" });
  const status = search.status ?? "";
  const keyword = search.keyword ?? "";
  const driftStatus = search.predicate ?? "";
  const page = search.page ?? 1;
  const pageSize = search.size ?? 20;
  const showE2E =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("showE2E") === "1";

  const [draftKeyword, setDraftKeyword] = useState(keyword);
  const [draftStatus, setDraftStatus] = useState(status);
  const [draftDrift, setDraftDrift] = useState(driftStatus);
  const { remove, driftCheck } = useTableMutations();
  const [driftMsg, setDriftMsg] = useState<string | null>(null);
  const fromSession =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("from") === "modeling";

  const setQuery = (patch: {
    keyword?: string;
    status?: string;
    drift?: string;
    page?: number;
    size?: number;
  }): void => {
    const merged = { keyword, status, drift: driftStatus, page, size: pageSize, ...patch };
    const next: Record<string, string | number> = {};
    if (merged.keyword !== "") next.keyword = merged.keyword;
    if (merged.status !== "") next.status = merged.status;
    if (merged.drift !== "") next.predicate = merged.drift;
    if (merged.page !== 1) next.page = merged.page;
    if (merged.size !== 20) next.size = merged.size;
    void navigate({ to: "/design/tables", search: next });
  };

  const tablesQuery = useTablesPage(page, pageSize, { status, keyword, driftStatus });
  const rows = (tablesQuery.data?.items ?? []).filter(
    (row) => showE2E || !isE2eName(row.tableName, row.displayName),
  );
  const tablesTotal = tablesQuery.data?.total ?? 0;
  const filtering = keyword !== "" || status !== "";

  const roleLabel = (role: string): string => {
    if (role === "SUB") return t("design.tables.roleSub");
    if (role === "MANAGED") return t("design.tables.roleManaged");
    if (role === "ASSOC") return t("design.tables.roleAssoc");
    return t("design.tables.roleMain");
  };

  const openPlans = (tableName: string): void => {
    void navigate({ to: "/design/tables/$tableKey/plans", params: { tableKey: tableName } });
  };
  const openLogs = (tableName: string): void => {
    void navigate({ to: "/design/tables/$tableKey/ddl-logs", params: { tableKey: tableName } });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("tables.title")}
        desc={t("design.tables.descOf", { total: tablesTotal })}
        actions={
          <Button
            variant="primary"
            size="sm"
            onClick={() => {
              void navigate({ to: "/design/tables/new" });
            }}
          >
            {t("tables.btnCreate")}
          </Button>
        }
      />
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
      <FilterBar
        onQuery={() => {
          setQuery({ keyword: draftKeyword, status: draftStatus, drift: draftDrift, page: 1 });
        }}
        onReset={() => {
          setDraftKeyword("");
          setDraftStatus("");
          setDraftDrift("");
          setQuery({ keyword: "", status: "", drift: "", page: 1 });
        }}
      >
        <FilterField label={t("design.tables.filterStatus")}>
          <Select
            value={draftStatus}
            onChange={setDraftStatus}
            ariaLabel={t("design.tables.filterStatus")}
            options={[
              { value: "", label: t("design.tables.filterAll") },
              { value: "DRAFT", label: t("tables.statusDraft") },
              { value: "ACTIVE", label: t("tables.statusActive") },
              { value: "ARCHIVED", label: t("tables.statusArchived") },
            ]}
          />
        </FilterField>
        <FilterField label={t("design.tables.filterDrift")}>
          <Select
            value={draftDrift}
            onChange={setDraftDrift}
            ariaLabel={t("design.tables.filterDrift")}
            options={[
              { value: "", label: t("design.tables.filterAll") },
              { value: "NOT_CHECKED", label: t("design.tables.driftNotChecked") },
              { value: "CONSISTENT", label: t("design.tables.driftConsistent") },
              { value: "DRIFT_DETECTED", label: t("design.tables.driftDetected") },
            ]}
          />
        </FilterField>
        <FilterField label={t("design.tables.filterKeyword")}>
          <Input
            value={draftKeyword}
            onChange={setDraftKeyword}
            ariaLabel={t("design.tables.filterKeyword")}
            placeholder="表名 / 显示名"
          />
        </FilterField>
      </FilterBar>
      {driftMsg !== null && <div {...stylex.props(styles.note)}>{driftMsg}</div>}
      <Panel flush {...stylex.props(styles.tableCard)}>
        <DataTable<TableEntry>
          columns={[
            {
              key: "tableName",
              label: t("tables.colTable"),
              mono: true,
              render: (row) => <KeyCap>{row.tableName}</KeyCap>,
            },
            {
              key: "displayName",
              label: t("tables.colDisplay"),
              render: (row) => row.displayName ?? "—",
            },
            {
              key: "role",
              label: t("tables.colRole"),
              render: (row) => <Tag tone="primary">{roleLabel(row.role)}</Tag>,
            },
            {
              key: "status",
              label: t("tables.colStatus"),
              render: (row) => (
                <div {...stylex.props(styles.statusCell)}>
                  <StatusChip status={row.status} />
                  {row.pendingPlanNo !== undefined && row.pendingPlanNo !== null && (
                    <Tag tone="warning" dot>
                      {row.pendingPlanNo} 在审
                    </Tag>
                  )}
                </div>
              ),
            },
            {
              key: "currentStructureVersion",
              label: t("tables.colVersion"),
              align: "right",
              render: (row) => `v${row.currentStructureVersion}`,
            },
            {
              key: "ownerFormKey",
              label: t("tables.colOwner"),
              render: (row) =>
                row.ownerFormKey !== null && row.ownerFormKey !== undefined ? (
                  <KeyCap tone="muted">{row.ownerFormKey}</KeyCap>
                ) : (
                  "—"
                ),
            },
            {
              key: "driftStatus",
              label: t("tables.colDrift"),
              render: (row) => <DriftTag drift={row.driftStatus} />,
            },
            {
              key: "updateTime",
              label: t("design.tables.colUpdated"),
              align: "right",
              render: (row) => fmtDateTime(row.updateTime),
            },
          ]}
          rows={rows}
          rowKey={(row) => row.tableName}
          loading={tablesQuery.isPending}
          empty={filtering ? t("design.tables.filterEmpty") : undefined}
          rowActions={(row) => (
            <>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  void navigate({
                    to: "/design/tables/$tableKey",
                    params: { tableKey: row.tableName },
                  });
                }}
              >
                {t("design.tables.actionStructure")}
              </Button>
              <Button variant="ghost" size="sm" onClick={() => openPlans(row.tableName)}>
                {t("design.tables.actionPlans")}
              </Button>
              <Button variant="ghost" size="sm" onClick={() => openLogs(row.tableName)}>
                {t("design.tables.actionLogs")}
              </Button>
              {row.status === "DRAFT" && (
                <Button
                  variant="ghost"
                  size="sm"
                  onClick={() => {
                    void remove.mutateAsync(row.tableName).catch((e: unknown) => {
                      setDriftMsg(e instanceof Error ? e.message : String(e));
                    });
                  }}
                >
                  {t("tables.btnDelete")}
                </Button>
              )}
              {row.status === "ACTIVE" && row.platform !== true && (
                <Button
                  variant="ghost"
                  size="sm"
                  onClick={() => {
                    void driftCheck
                      .mutateAsync(row.tableName)
                      .then((report) => {
                        const diffs = report.differences ?? [];
                        setDriftMsg(
                          diffs.length === 0
                            ? `${row.tableName}: ${t("design.tables.driftConsistent")}`
                            : `${row.tableName}: ${diffs.join("; ")}`,
                        );
                      })
                      .catch((e: unknown) => {
                        setDriftMsg(e instanceof Error ? e.message : String(e));
                      });
                  }}
                >
                  {t("tables.btnDrift")}
                </Button>
              )}
            </>
          )}
          ariaLabel="表清单"
        />
        {tablesTotal > 0 && (
          <div {...stylex.props(styles.paginationRow)}>
            <Pagination
              page={page}
              pageSize={pageSize}
              total={tablesTotal}
              onChange={(nextPage, nextPageSize) => {
                setQuery({ page: nextPage, size: nextPageSize });
              }}
              ariaLabel="表清单分页"
            />
          </div>
        )}
      </Panel>
      <div {...stylex.props(styles.note)}>
        双通道并存：平台自有表走 Exposed
        Migrations；业务动态表（wo_*）走本页审核执行通道——owner_form_key 首绑锁定，跨 form_key 共表
        = 绑定与发布校验双重拦截（422）。
      </div>
    </div>
  );
}
