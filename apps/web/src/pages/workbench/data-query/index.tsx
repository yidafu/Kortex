// 数据查询页（路由布局方案 §4.1 / §6.1——W2 批改造：PageHeader + 左树搜索 + E2E 数据卫生 +
// @kortex/ui Pagination + table/page/size 进 URL（listSearch.tab 位承载表名——validateSearch
// 冻结，增设 table 位随主会话接线，报告登记）。TableTree 216 左树 → ConditionBar → DataGrid →
// 分页器；PAGE_SIZE 20 缺省；422 熔断错误信封 message 直显。行点击 = 只读详情抽屉（全字段
// Dialog）；主表行「详情」钮 → 单据详情路由（WB5 入口，既有行为保持）。
import { ApiError } from "@kortex/api-client";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { Button, Dialog, Empty, Input, PageHeader, Pagination, Panel, Tag } from "@kortex/ui";
import { isE2eName } from "../../../lib/fmt";
import type { DataRow, DataRowCondition, DataSchemaColumn } from "../runtime-client";
import { ensureWorkbenchStrings } from "../strings";
import { useDataRows, useDataSchema, useDataTableList } from "./data-queries";
import { ConditionBar } from "./condition-bar";
import { columnLabelOf, DataGrid } from "./data-grid";
import { TableTree } from "./table-tree";
import { cellValueOf, formatCell } from "./format-cell";
import type { ConditionDraft } from "./ops-matrix";

const DEFAULT_PAGE_SIZE = 20;
const PAGE_SIZE_OPTIONS: readonly number[] = [20, 50, 100];

const styles = stylex.create({
  page: {
    display: "flex",
    flex: 1,
    flexDirection: "column",
    gap: 12,
    minWidth: 0,
  },
  body: {
    display: "flex",
    flex: 1,
    gap: 16,
    minHeight: 0,
  },
  left: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexShrink: 0,
    flexDirection: "column",
    gap: 8,
    minWidth: 0,
    overflowY: "auto",
    padding: 12,
    width: 216,
  },
  treeSearch: { flexShrink: 0 },
  main: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    gap: 12,
    minWidth: 0,
  },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    minHeight: 0,
  },
  pager: {
    alignItems: "center",
    display: "flex",
    justifyContent: "space-between",
    padding: "10px 14px",
  },
  error: { color: "var(--kx-danger)", fontSize: 12.5 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  errorBar: {
    backgroundColor: "var(--kx-danger-soft)",
    borderRadius: 6,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    margin: "8px 14px 0",
    padding: "6px 10px",
  },
  drawerGrid: {
    alignItems: "baseline",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 12,
    padding: "6px 0",
  },
  drawerLabel: { color: "var(--kx-fg-muted)", flexShrink: 0, fontSize: 12, width: 140 },
  drawerValue: {
    color: "var(--kx-fg)",
    fontSize: 12.5,
    minWidth: 0,
    overflowWrap: "anywhere",
  },
});

export function WorkbenchDataQueryPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const search = useSearch({ from: "/workbench/data-query" }) as {
    keyword?: string;
    tab?: string;
    page?: number;
    size?: number;
  };
  const selectedTable = search.tab ?? null;
  const page = search.page ?? 1;
  const pageSize = search.size ?? DEFAULT_PAGE_SIZE;

  // 条件条状态机：draft 编辑态（不进 queryKey）/ applied 应用态（快照提交 + page → 1）
  const [draft, setDraft] = useState<readonly ConditionDraft[]>([]);
  const [applied, setApplied] = useState<readonly DataRowCondition[]>([]);
  const [treeKeyword, setTreeKeyword] = useState(() => search.keyword ?? "");
  const [showE2e, setShowE2e] = useState(
    () => new URLSearchParams(window.location.search).get("showE2E") === "1",
  );
  const [inspectRow, setInspectRow] = useState<DataRow | null>(null);

  const tables = useDataTableList();
  const schema = useDataSchema(selectedTable);
  const columns = schema.data?.columns ?? [];

  // 表切换经 URL 直载时 applied 可能残留他表条件——按当前 schema 列白名单派生有效集
  // （渲染期派生，勿 effect setState）
  const effectiveApplied = applied.filter((condition) =>
    columns.some((column) => column.columnName === condition.field),
  );
  const rows = useDataRows({
    tableName: selectedTable,
    applied: effectiveApplied,
    page,
    pageSize,
  });

  // 左树搜索（客户端过滤——/tables 无 keyword 服务端参数）+ E2E 数据卫生
  const treeKeywordLower = treeKeyword.trim().toLowerCase();
  const treeEntries = (tables.data ?? [])
    .filter((entry) => showE2e || !isE2eName(entry.tableName, entry.displayName))
    .filter(
      (entry) =>
        treeKeywordLower === "" ||
        entry.tableName.toLowerCase().includes(treeKeywordLower) ||
        (entry.displayName ?? "").toLowerCase().includes(treeKeywordLower),
    );

  const patchSearch = (patch: { tab?: string; page?: number; size?: number; keyword?: string }) => {
    void navigate({
      to: "/workbench/data-query",
      search: (prev: typeof search) => ({ ...prev, ...patch }),
    });
  };

  const pickTable = (tableName: string) => {
    setDraft([]);
    setApplied([]);
    patchSearch({ tab: tableName, page: 1 });
  };

  const apply = (conditions: readonly DataRowCondition[]) => {
    setApplied(conditions);
    patchSearch({ page: 1 });
  };
  const reset = () => {
    setDraft([]);
    setApplied([]);
    patchSearch({ page: 1 });
  };

  // WB5 入口接线：主表行「详情」→ 单据详情路由（businessKey 随行携带，子 / 孙行无键不渲染）
  const openDetail = (businessKey: string) => {
    void navigate({ to: "/workbench/orders/$businessKey", params: { businessKey } });
  };

  const queryError = rows.error;
  const total = rows.data?.total ?? 0;

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("workbench.dataQuery.title")}
        desc={
          selectedTable !== null
            ? t("workbench.dataQuery.totalRows", { total })
            : t("workbench.dataQuery.pickTable")
        }
        actions={
          <Button size="sm" variant="ghost" onClick={() => setShowE2e((prev) => !prev)}>
            {showE2e ? t("workbench.list.hideE2e") : t("workbench.list.showE2e")}
          </Button>
        }
      />
      <div {...stylex.props(styles.body)}>
        <div {...stylex.props(styles.left)}>
          <div {...stylex.props(styles.treeSearch)}>
            <Input
              value={treeKeyword}
              onChange={setTreeKeyword}
              size="sm"
              placeholder={t("workbench.dataQuery.searchTable")}
              ariaLabel={t("workbench.dataQuery.searchTable")}
            />
          </div>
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
          ) : treeEntries.length === 0 ? (
            <Empty text={t("workbench.dataQuery.searchEmpty")} />
          ) : (
            <TableTree entries={treeEntries} selected={selectedTable} onSelect={pickTable} />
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
                    applied={effectiveApplied}
                    onApply={apply}
                    onReset={reset}
                  />
                )}
              </Panel>
              <div {...stylex.props(styles.card)}>
                {queryError !== undefined && queryError !== null ? (
                  <div role="alert" {...stylex.props(styles.errorBar)}>
                    {t("workbench.dataQuery.queryFailed", {
                      message:
                        queryError instanceof ApiError
                          ? `${queryError.message}（${queryError.code}）`
                          : String(queryError),
                    })}
                  </div>
                ) : null}
                {rows.data !== undefined && rows.data.items.length === 0 && !rows.isPending ? (
                  <div style={{ padding: 16 }}>
                    <Empty text={t("workbench.dataQuery.empty")} />
                  </div>
                ) : columns.length === 0 ? (
                  <div style={{ padding: 12 }}>
                    <span {...stylex.props(styles.muted)}>…</span>
                  </div>
                ) : (
                  <div style={{ padding: "0 6px" }}>
                    <DataGrid
                      columns={columns}
                      page={rows.data}
                      boolYes={t("workbench.dataQuery.boolYes")}
                      boolNo={t("workbench.dataQuery.boolNo")}
                      onOpenDetail={openDetail}
                      onRowInspect={setInspectRow}
                    />
                  </div>
                )}
                <div {...stylex.props(styles.pager)}>
                  <Pagination
                    page={page}
                    pageSize={pageSize}
                    total={total}
                    pageSizeOptions={PAGE_SIZE_OPTIONS}
                    onChange={(nextPage, nextSize) =>
                      patchSearch({ page: nextPage, size: nextSize })
                    }
                    ariaLabel={t("workbench.dataQuery.title")}
                  />
                  {rows.isFetching && !rows.isPending ? <Tag tone="muted">…</Tag> : null}
                </div>
              </div>
            </>
          )}
        </div>
      </div>
      <Dialog
        open={inspectRow !== null}
        onOpenChange={(open) => {
          if (!open) setInspectRow(null);
        }}
        title={t("workbench.dataQuery.rowInspect")}
        hint={selectedTable ?? undefined}
      >
        {inspectRow !== null && columns.length > 0 ? (
          <div>
            {columns.map((column) => (
              <div key={column.columnName} {...stylex.props(styles.drawerGrid)}>
                <span {...stylex.props(styles.drawerLabel)}>
                  {columnLabelOf(column, t)}
                  <span {...stylex.props(styles.muted)}> · {column.columnName}</span>
                </span>
                <span {...stylex.props(styles.drawerValue)}>
                  {formatRowCell(
                    column,
                    inspectRow,
                    t("workbench.dataQuery.boolYes"),
                    t("workbench.dataQuery.boolNo"),
                  )}
                </span>
              </div>
            ))}
            {inspectRow.businessKey !== undefined && inspectRow.businessKey !== "" ? (
              <div {...stylex.props(styles.drawerGrid)}>
                <span {...stylex.props(styles.drawerLabel)}>
                  {t("workbench.list.colBusinessKey")}
                </span>
                <span {...stylex.props(styles.drawerValue)}>{inspectRow.businessKey}</span>
              </div>
            ) : null}
          </div>
        ) : null}
      </Dialog>
    </div>
  );
}

/** 抽屉单元格格式化（DataGrid renderCell 同口径——布尔本地化 / 时间截断 / 多值拆解） */
function formatRowCell(
  column: DataSchemaColumn,
  row: DataRow,
  boolYes: string,
  boolNo: string,
): string {
  const view = formatCell(column, cellValueOf(row, column.columnName), boolYes, boolNo);
  if (view.tokens.length === 0) return "—";
  return view.tokens.join(" / ");
}
