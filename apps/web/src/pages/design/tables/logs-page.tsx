import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { Pagination } from "@kortex/ui";
import { useDdlLogs } from "./api";

// DDL 台账页（/design/tables/$tableKey/ddl-logs——路由化拆分，服务端按表过滤只读流水）。
// kx_ddl_change_log 只追加——应用层仅 INSERT，成功失败均落行。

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
  crumbLink: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    padding: 0,
    textDecoration: "underline",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbMono: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    maxWidth: 1560,
    marginInline: "auto",
    width: "100%",
    padding: "16px 24px 8px",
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
  chipSuccess: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
    color: "var(--kx-success)",
  },
  chipDanger: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    color: "var(--kx-danger)",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
});

export function TableDdlLogsPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  // from = 本路由自身 id（平铺兄弟路由下，父段路由不在匹配树——from 指向 $tableKey 会抛错）
  const { tableKey } = useParams({ from: "/design/tables/$tableKey/ddl-logs" });
  // 服务端分页（GET /ddl-change-logs 契约 page/size + tableName 过滤；只追加流水按页拉取）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const logsQuery = useDdlLogs(tableKey, page, pageSize);
  const logs = logsQuery.data?.items ?? [];
  const logsTotal = logsQuery.data?.total ?? 0;

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <button
          type="button"
          {...stylex.props(styles.crumbLink)}
          onClick={() => void navigate({ to: "/design/tables" })}
        >
          {t("tables.backToList")}
        </button>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbMono)}>{tableKey}</span>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("tables.tabLogs")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.block)}>
          {logsQuery.isPending ? (
            <span {...stylex.props(styles.muted)}>加载中…</span>
          ) : logs.length === 0 ? (
            <span {...stylex.props(styles.muted)}>{t("tables.logsEmpty")}</span>
          ) : (
            <table {...stylex.props(styles.cols)}>
              <thead>
                <tr>
                  <th {...stylex.props(styles.colsTh)}>时间</th>
                  <th {...stylex.props(styles.colsTh)}>方案</th>
                  <th {...stylex.props(styles.colsTh)}>表</th>
                  <th {...stylex.props(styles.colsTh)}>操作</th>
                  <th {...stylex.props(styles.colsTh)}>DDL</th>
                  <th {...stylex.props(styles.colsTh)}>操作人</th>
                  <th {...stylex.props(styles.colsTh)}>结果</th>
                </tr>
              </thead>
              <tbody>
                {logs.map((log) => (
                  <tr key={log.logId}>
                    <td {...stylex.props(styles.colsTd)}>{log.createTime}</td>
                    <td {...stylex.props(styles.colsTd)}>{log.planNo ?? "—"}</td>
                    <td {...stylex.props(styles.colsTd)}>{log.tableName}</td>
                    <td>{log.operation}</td>
                    <td {...stylex.props(styles.muted)}>{log.ddlText.slice(0, 80)}</td>
                    <td>{log.operator}</td>
                    <td>
                      <span
                        {...stylex.props(
                          styles.chip,
                          log.result === "SUCCESS" ? styles.chipSuccess : styles.chipDanger,
                        )}
                      >
                        {log.result}
                      </span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          {logsTotal > 0 && (
            <Pagination
              page={page}
              pageSize={pageSize}
              total={logsTotal}
              onChange={(nextPage, nextPageSize) => {
                setPage(nextPage);
                setPageSize(nextPageSize);
              }}
              ariaLabel="DDL 台账分页"
            />
          )}
        </div>
        <div {...stylex.props(styles.note)}>
          kx_ddl_change_log 只追加——应用层仅 INSERT，成功失败均落行（含
          operator/checksum/duration_ms）。
        </div>
      </div>
    </div>
  );
}
