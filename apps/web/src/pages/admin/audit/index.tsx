// 操作日志清单页（/admin/audit/op-logs——路由布局方案 §6.3 接入与审计段：筛选
// logType/操作人/时间/关键词 + 详情字段级明细与数据变更 row 级四态；单据轨迹按 traceId
// 聚合时间线独立路由）。模板 A：PageHeader + FilterBar + DataTable + Pagination。
// 分页/筛选暂用本地态——路由未挂（C1 主会话接线后 validateSearch listSearch 收编 URL）。
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  RowActions,
  Select,
  Tag,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { fmtCount, fmtDateTime, isE2eName } from "../../../lib/fmt";
import { emptyOpLogFilters, errText, useOpLogsPage, type OpLogFilters } from "./api";
import type { OperationLog } from "./api-types";
import { ensureAuditStrings } from "./strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    paddingBottom: 12,
  },
  actorCell: { display: "flex", flexDirection: "column", gap: 2 },
  summaryCell: { display: "flex", flexDirection: "column", gap: 2 },
  failText: { color: "var(--kx-danger)", fontSize: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  hintRow: { color: "var(--kx-fg-muted)", fontSize: 12, padding: "8px 14px 0" },
  errorRow: {
    backgroundColor: "color-mix(in srgb, var(--kx-danger) 8%, transparent)",
    borderRadius: 8,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    margin: "8px 14px 0",
    padding: "8px 12px",
  },
});

const logTypeOptions = [
  { value: "", label: "全部类型" },
  { value: "DOCUMENT_OP", label: "单据操作" },
  { value: "FORM_DATA", label: "表单数据" },
  { value: "CONFIG", label: "配置变更" },
  { value: "AUDIT_ACCESS", label: "审计访问" },
];

export function AuditOpLogsListPage() {
  ensureAuditStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  // ?showE2E=1 放行 E2E 命名空间数据（路由未挂——useSearch 宽松读取，C1 接线后语义不变）
  const search = useSearch({ strict: false }) as { showE2E?: string };
  const showE2E = search.showE2E === "1";

  const [draft, setDraft] = useState<OpLogFilters>(emptyOpLogFilters);
  const [applied, setApplied] = useState<OpLogFilters>(emptyOpLogFilters);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);

  const query = useOpLogsPage(applied, page, pageSize, showE2E);

  const allRows = query.data?.items ?? [];
  // E2E 数据卫生过滤（逐渲染直接派生——见 dispatch/rules 同口径注记）
  const rows = showE2E ? allRows : allRows.filter((row) => !isE2eName(row.actorKey, row.actorName));
  const hiddenCount = allRows.length - rows.length;
  const total = query.data?.total ?? 0;

  const setDraftField = (key: keyof OpLogFilters, value: string): void => {
    setDraft((prev) => ({ ...prev, [key]: value }) as OpLogFilters);
  };

  const applyFilters = (): void => {
    setApplied(draft);
    setPage(1);
  };
  const resetFilters = (): void => {
    setDraft(emptyOpLogFilters);
    setApplied(emptyOpLogFilters);
    setPage(1);
  };

  const openDetail = (row: OperationLog): void => {
    void navigate({ to: `/admin/audit/op-logs/${row.id}` });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("nav.item.admin.audit.opLogs")}
        desc={t("audit.common.totalRows", { total: fmtCount(total) })}
        status={
          query.data?.dataScope !== undefined
            ? {
                label:
                  query.data.dataScope === "AUDITOR_FULL"
                    ? t("audit.list.dataScopeAuditor")
                    : t("audit.list.dataScopeParticipant"),
                tone: query.data.dataScope === "AUDITOR_FULL" ? "success" : "muted",
              }
            : undefined
        }
      />
      <FilterBar
        onQuery={applyFilters}
        onReset={resetFilters}
        queryLabel={t("audit.common.query")}
        resetLabel={t("audit.common.reset")}
      >
        <FilterField label={t("audit.list.filterLogType")}>
          <Select
            value={draft.logType}
            onChange={(value) => setDraftField("logType", value)}
            options={logTypeOptions}
            ariaLabel={t("audit.list.filterLogType")}
          />
        </FilterField>
        <FilterField label={t("audit.list.filterActor")}>
          <Input
            value={draft.actorId}
            onChange={(value) => setDraftField("actorId", value)}
            ariaLabel={t("audit.list.filterActor")}
            placeholder="wang-wei"
            mono
          />
        </FilterField>
        <FilterField label={t("audit.list.filterKeyword")}>
          <Input
            value={draft.keyword}
            onChange={(value) => setDraftField("keyword", value)}
            ariaLabel={t("audit.list.filterKeyword")}
            mono
          />
        </FilterField>
        <FilterField label={t("audit.list.filterDateFrom")}>
          <Input
            type="date"
            value={draft.createdFrom}
            onChange={(value) => setDraftField("createdFrom", value)}
            ariaLabel={t("audit.list.filterDateFrom")}
            width={160}
          />
        </FilterField>
        <FilterField label={t("audit.list.filterDateTo")}>
          <Input
            type="date"
            value={draft.createdTo}
            onChange={(value) => setDraftField("createdTo", value)}
            ariaLabel={t("audit.list.filterDateTo")}
            width={160}
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(styles.card)}>
        <DataTable<OperationLog>
          ariaLabel={t("nav.item.admin.audit.opLogs")}
          columns={[
            {
              key: "createdAt",
              label: t("audit.list.colTime"),
              render: (row) => fmtDateTime(row.createdAt),
            },
            {
              key: "actorName",
              label: t("audit.list.colActor"),
              render: (row) => (
                <div {...stylex.props(styles.actorCell)}>
                  <span>{row.actorName}</span>
                  <span {...stylex.props(styles.muted)}>{row.actorKey}</span>
                </div>
              ),
            },
            {
              key: "logType",
              label: t("audit.list.colType"),
              render: (row) => (
                <Tag tone={row.logType === "CONFIG" ? "violet" : "primary"} dot>
                  {t(`audit.logType.${row.logType}`)}
                </Tag>
              ),
            },
            {
              key: "businessKey",
              label: t("audit.list.colTarget"),
              mono: true,
              render: (row) => row.businessKey ?? row.bizType ?? "—",
            },
            {
              key: "opType",
              label: t("audit.list.colSummary"),
              render: (row) => (
                <div {...stylex.props(styles.summaryCell)}>
                  <span {...stylex.props(styles.muted)}>{row.opType}</span>
                  {row.opResult === "FAILURE" && (
                    <span {...stylex.props(styles.failText)}>
                      {row.errorMessage ?? row.errorCode ?? "—"}
                    </span>
                  )}
                </div>
              ),
            },
          ]}
          rows={rows}
          rowKey={(row) => String(row.id)}
          loading={query.isPending}
          empty={
            applied.keyword !== "" ||
            applied.actorId !== "" ||
            applied.logType !== "" ||
            applied.createdFrom !== "" ||
            applied.createdTo !== ""
              ? t("audit.list.emptyFiltered")
              : t("audit.list.empty")
          }
          onRowClick={openDetail}
          rowActions={(row) => (
            <RowActions>
              <Button size="sm" variant="ghost" onClick={() => openDetail(row)}>
                {t("audit.common.detail")}
              </Button>
            </RowActions>
          )}
        />
        {hiddenCount > 0 && (
          <div {...stylex.props(styles.hintRow)}>
            {t("audit.common.e2eHidden", { count: hiddenCount })}
          </div>
        )}
        {query.isError && (
          <div role="alert" {...stylex.props(styles.errorRow)}>
            {t("audit.common.loadFailed", { message: errText(query.error) })}
          </div>
        )}
        <Pagination
          page={page}
          pageSize={pageSize}
          total={total}
          onChange={(nextPage, nextPageSize) => {
            setPage(nextPage);
            setPageSize(nextPageSize);
          }}
          ariaLabel={t("nav.item.admin.audit.opLogs")}
        />
      </div>
    </div>
  );
}
