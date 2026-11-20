// 数据查询页（§2-6：TableTree → ConditionBar → DataGrid → 分页器；PAGE_SIZE 20 服务端
// 分页；422 熔断错误信封 message 直显——conditions ≤10 / 白名单 / minContains 等阈值族
// 由服务端权威判定，前端条件条矩阵前置校验为第一道）。
import { ApiError } from "@kortex/api-client";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { Button, Empty, Panel, Tag } from "@kortex/ui";
import type { DataRowCondition } from "../runtime-client";
import { useDataRows, useDataSchema, useDataTableList } from "./data-queries";
import { ConditionBar } from "./condition-bar";
import { DataGrid } from "./data-grid";
import { TableTree } from "./table-tree";
import type { ConditionDraft } from "./ops-matrix";

const PAGE_SIZE = 20;

const styles = stylex.create({
  page: {
    display: "flex",
    gap: 16,
    height: "calc(100vh - 48px)",
    minHeight: 0,
    padding: "16px 24px",
  },
  left: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    flexShrink: 0,
    minWidth: 0,
    overflowY: "auto",
    padding: 12,
    width: 216,
  },
  main: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    gap: 12,
    minWidth: 0,
    overflowY: "auto",
  },
  pager: { alignItems: "center", display: "flex", gap: 8 },
  error: { color: "var(--kx-danger)", fontSize: 12.5 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

export function WorkbenchDataQueryPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [selectedTable, setSelectedTable] = useState<string | null>(null);
  // 条件条状态机：draft 编辑态（不进 queryKey）/ applied 应用态（快照提交 + page → 1）
  const [draft, setDraft] = useState<readonly ConditionDraft[]>([]);
  const [applied, setApplied] = useState<readonly DataRowCondition[]>([]);
  const [page, setPage] = useState(1);

  const tables = useDataTableList();
  const schema = useDataSchema(selectedTable);
  const rows = useDataRows({ tableName: selectedTable, applied, page, pageSize: PAGE_SIZE });

  const columns = schema.data?.columns ?? [];

  const apply = (conditions: readonly DataRowCondition[]) => {
    setApplied(conditions);
    setPage(1);
  };
  const reset = () => {
    setDraft([]);
    setApplied([]);
    setPage(1);
  };
  const pickTable = (tableName: string) => {
    setSelectedTable(tableName);
    setDraft([]);
    setApplied([]);
    setPage(1);
  };

  const totalPages = rows.data?.totalPages ?? null;
  const queryError = rows.error;

  // WB5 入口接线：主表行「详情」→ 单据详情路由（businessKey 随行携带，子 / 孙行无键不渲染）
  const openDetail = (businessKey: string) => {
    void navigate({ to: "/workbench/orders/$businessKey", params: { businessKey } });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.left)}>
        {tables.isError ? (
          <Empty
            text={t("workbench.dataQuery.tablesLoadFailed")}
            action={
              <Button size="sm" onClick={() => void tables.refetch()}>
                {t("workbench.dataQuery.retry")}
              </Button>
            }
          />
        ) : tables.data === undefined ? (
          <span {...stylex.props(styles.muted)}>…</span>
        ) : (
          <TableTree entries={tables.data} selected={selectedTable} onSelect={pickTable} />
        )}
      </div>
      <div {...stylex.props(styles.main)}>
        {selectedTable === null ? (
          <Panel title={t("workbench.dataQuery.title")}>
            <Empty text={t("workbench.dataQuery.pickTable")} />
          </Panel>
        ) : (
          <>
            <Panel
              title={t("workbench.dataQuery.conditionTitle")}
              hint={selectedTable}
              actions={
                <span {...stylex.props(styles.muted)}>
                  {schema.data !== undefined
                    ? `${schema.data.tableType}${schema.data.schemaVersion !== undefined ? ` · v${schema.data.schemaVersion}` : ""}`
                    : ""}
                </span>
              }
            >
              {schema.isError ? (
                <Empty text={t("workbench.dataQuery.schemaLoadFailed")} />
              ) : columns.length === 0 ? (
                <span {...stylex.props(styles.muted)}>…</span>
              ) : (
                <ConditionBar
                  columns={columns}
                  draft={draft}
                  onDraftChange={setDraft}
                  applied={applied}
                  onApply={apply}
                  onReset={reset}
                />
              )}
            </Panel>
            <Panel
              title={selectedTable}
              hint={
                rows.data !== undefined ? (
                  <span>{t("workbench.dataQuery.totalRows", { total: rows.data.total })}</span>
                ) : undefined
              }
              flush
            >
              {queryError !== undefined && queryError !== null ? (
                <div style={{ padding: 12 }}>
                  <span {...stylex.props(styles.error)}>
                    {t("workbench.dataQuery.queryFailed", {
                      message:
                        queryError instanceof ApiError
                          ? `${queryError.message}（${queryError.code}）`
                          : String(queryError),
                    })}
                  </span>
                </div>
              ) : rows.data !== undefined && rows.data.items.length === 0 ? (
                <div style={{ padding: 16 }}>
                  <Empty text={t("workbench.dataQuery.empty")} />
                </div>
              ) : columns.length === 0 ? (
                <div style={{ padding: 12 }}>
                  <span {...stylex.props(styles.muted)}>…</span>
                </div>
              ) : (
                <DataGrid
                  columns={columns}
                  page={rows.data}
                  boolYes={t("workbench.dataQuery.boolYes")}
                  boolNo={t("workbench.dataQuery.boolNo")}
                  onOpenDetail={openDetail}
                />
              )}
            </Panel>
            <div {...stylex.props(styles.pager)}>
              <Button
                size="sm"
                disabled={page <= 1}
                onClick={() => setPage((p) => Math.max(1, p - 1))}
              >
                {t("workbench.dataQuery.pagePrev")}
              </Button>
              <span {...stylex.props(styles.muted)}>
                {totalPages !== null
                  ? t("workbench.dataQuery.pageInfo", { page, totalPages })
                  : t("workbench.dataQuery.pageInfo", { page, totalPages: "-" })}
              </span>
              <Button
                size="sm"
                disabled={totalPages === null || page >= totalPages}
                onClick={() => setPage((p) => p + 1)}
              >
                {t("workbench.dataQuery.pageNext")}
              </Button>
              {rows.isFetching && !rows.isPending ? <Tag tone="muted">…</Tag> : null}
            </div>
          </>
        )}
      </div>
    </div>
  );
}
