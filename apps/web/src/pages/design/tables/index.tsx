import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useNavigate } from "@tanstack/react-router";
import { Pagination } from "@kortex/ui";
import { TABLES_TITLE } from "@kortex/i18n";
import { StatusChip } from "./status-chips";
import { useTableMutations, useTablesPage } from "./api";

// 表清单列表页（R6 表结构先行——模块入口；列表 → 详情结构化的清单页）。
// 建模画布 / 方案与审核 / DDL 台账 / 新建表 = 按 tableKey 的独立子路由（routes.tsx）；
// 工作台向导第②步深链（?from=modeling）时显示会话上下文条（步骤条迷你态 current=②）。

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
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    padding: "16px 24px 8px",
  },
  p1: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 10,
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  cols: {
    borderCollapse: "collapse",
    fontSize: 12.5,
    width: "100%",
  },
  colsTh: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    padding: "6px 8px",
    textAlign: "left",
  },
  colsTd: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    fontFamily: "var(--kx-font-mono)",
    fontVariantNumeric: "tabular-nums",
    padding: "6px 8px",
    verticalAlign: "top",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  chip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    display: "inline-flex",
    fontSize: 12,
    padding: "2px 8px",
    whiteSpace: "nowrap",
  },
  chipPrimary: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    color: "var(--kx-primary)",
  },
  chipSuccess: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
    color: "var(--kx-success)",
  },
  chipWarning: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    color: "var(--kx-warning)",
  },
  btn: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border-2)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    gap: 5,
    minHeight: 28,
    padding: "3px 10px",
  },
  btnPrimary: {
    backgroundColor: "var(--kx-primary)",
    borderColor: "var(--kx-primary)",
    color: "var(--kx-primary-fg)",
  },
  btnDanger: {
    backgroundColor: "var(--kx-danger)",
    borderColor: "var(--kx-danger)",
    color: "var(--kx-primary-fg)",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
  statusCell: {
    display: "flex",
    gap: 4,
    flexWrap: "wrap",
  },
});

export function TablesListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  // 服务端分页（GET /tables 契约 page/size——Page 载体 total 随响应带出）；
  // 翻页 = setState → queryKey 变化 → 真实 refetch（keepPreviousData 保持翻页平滑）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const tablesQuery = useTablesPage(page, pageSize);
  const tables = tablesQuery.data?.items ?? [];
  const tablesTotal = tablesQuery.data?.total ?? 0;
  const { remove, driftCheck } = useTableMutations();
  const [driftMsg, setDriftMsg] = useState<string | null>(null);
  const fromSession =
    typeof URLSearchParams !== "undefined" &&
    new URLSearchParams(typeof window !== "undefined" ? window.location.search : "").get("from") ===
      "modeling";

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
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.p1)}>
          <div {...stylex.props(styles.toolrow)}>
            <button
              type="button"
              {...stylex.props(styles.btn, styles.btnPrimary)}
              onClick={() => void navigate({ to: "/design/tables/new" })}
            >
              {t("tables.btnCreate")}
            </button>
            {driftMsg !== null && <span {...stylex.props(styles.note)}>{driftMsg}</span>}
          </div>
          <div {...stylex.props(styles.block)}>
            {tablesQuery.isPending ? (
              <span {...stylex.props(styles.muted)}>加载中…</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colTable")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colDisplay")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colRole")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colStatus")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colVersion")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colOwner")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colDrift")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("tables.colOperation")}</th>
                  </tr>
                </thead>
                <tbody>
                  {tables.map((row) => (
                    <tr key={row.tableName}>
                      <td {...stylex.props(styles.colsTd)}>{row.tableName}</td>
                      <td {...stylex.props(styles.muted)}>{row.displayName ?? "—"}</td>
                      <td>
                        <span {...stylex.props(styles.chip, styles.chipPrimary)}>{row.role}</span>
                      </td>
                      <td>
                        <div {...stylex.props(styles.statusCell)}>
                          <StatusChip status={row.status} />
                          {row.pendingPlanNo !== undefined && row.pendingPlanNo !== null && (
                            <span {...stylex.props(styles.chip, styles.chipWarning)}>
                              {row.pendingPlanNo} 在审
                            </span>
                          )}
                        </div>
                      </td>
                      <td {...stylex.props(styles.colsTd)}>v{row.currentStructureVersion}</td>
                      <td {...stylex.props(styles.colsTd)}>{row.ownerFormKey ?? "—"}</td>
                      <td>
                        <span
                          {...stylex.props(
                            styles.chip,
                            row.driftStatus === "CONSISTENT" ? styles.chipSuccess : styles.chip,
                          )}
                        >
                          {row.driftStatus}
                        </span>
                      </td>
                      <td>
                        <div {...stylex.props(styles.statusCell)}>
                          <button
                            type="button"
                            {...stylex.props(styles.btn)}
                            onClick={() =>
                              void navigate({
                                to: "/design/tables/$tableKey",
                                params: { tableKey: row.tableName },
                              })
                            }
                          >
                            {t("tables.btnModel")}
                          </button>
                          {row.status === "DRAFT" && (
                            <button
                              type="button"
                              {...stylex.props(styles.btn, styles.btnDanger)}
                              onClick={() => {
                                void remove.mutateAsync(row.tableName).catch((e: unknown) => {
                                  setDriftMsg(e instanceof Error ? e.message : String(e));
                                });
                              }}
                            >
                              {t("tables.btnDelete")}
                            </button>
                          )}
                          {row.status === "ACTIVE" && row.platform !== true && (
                            <button
                              type="button"
                              {...stylex.props(styles.btn)}
                              onClick={() => {
                                void driftCheck
                                  .mutateAsync(row.tableName)
                                  .then((report) => {
                                    const diffs = report.differences ?? [];
                                    setDriftMsg(
                                      diffs.length === 0
                                        ? `${row.tableName}: CONSISTENT`
                                        : `${row.tableName}: ${diffs.join("; ")}`,
                                    );
                                  })
                                  .catch((e: unknown) => {
                                    setDriftMsg(e instanceof Error ? e.message : String(e));
                                  });
                              }}
                            >
                              {t("tables.btnDrift")}
                            </button>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
          {tablesTotal > 0 && (
            <Pagination
              page={page}
              pageSize={pageSize}
              total={tablesTotal}
              onChange={(nextPage, nextPageSize) => {
                setPage(nextPage);
                setPageSize(nextPageSize);
              }}
              ariaLabel="表清单分页"
            />
          )}
          <div {...stylex.props(styles.note)}>
            双通道并存：平台自有表走 Exposed
            Migrations；业务动态表（wo_*）走本页审核执行通道——owner_form_key 首绑锁定，跨 form_key
            共表 = 绑定与发布校验双重拦截（422）。
          </div>
        </div>
      </div>
    </div>
  );
}
