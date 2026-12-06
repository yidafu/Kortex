import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useParams } from "@tanstack/react-router";
import { Pagination, Table, TBody, Td, Th, THead, Tr } from "@kortex/ui";
import { useDdlLogs } from "./api";
import { TableDetailScaffold } from "./$tableKey/detail-scaffold";
import { fmtDateTime } from "../../../lib/fmt";

// DDL 台账页（/design/tables/$tableKey/ddl-logs = 表详情「DDL 台账」页签——统一详情页头 + 页签脚手架；
// 服务端按表过滤只读流水）。kx_ddl_change_log 只追加——应用层仅 INSERT，成功失败均落行。

const styles = stylex.create({
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    width: "100%",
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
  paginationRow: {
    // 分页条与表格行脱开（卡内底部留白——与 forms 清单卡同款间距口径）
    marginTop: 10,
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
  // from = 本路由自身 id（平铺兄弟路由下，父段路由不在匹配树——from 指向 $tableKey 会抛错）
  const { tableKey } = useParams({ from: "/design/tables/$tableKey/ddl-logs" });
  // 服务端分页（GET /ddl-change-logs 契约 page/size + tableName 过滤；只追加流水按页拉取）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const logsQuery = useDdlLogs(tableKey, page, pageSize);
  const logs = logsQuery.data?.items ?? [];
  const logsTotal = logsQuery.data?.total ?? 0;

  return (
    <TableDetailScaffold tableKey={tableKey} active="ddl-logs">
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.block)}>
          {logsQuery.isPending ? (
            <span {...stylex.props(styles.muted)}>加载中…</span>
          ) : logs.length === 0 ? (
            <span {...stylex.props(styles.muted)}>{t("tables.logsEmpty")}</span>
          ) : (
            <Table ariaLabel="DDL 台账">
              <THead>
                <Tr>
                  <Th>时间</Th>
                  <Th>方案</Th>
                  <Th>表</Th>
                  <Th>操作</Th>
                  <Th>DDL</Th>
                  <Th>操作人</Th>
                  <Th>结果</Th>
                </Tr>
              </THead>
              <TBody>
                {logs.map((log) => (
                  <Tr key={log.logId}>
                    <Td mono style={{ verticalAlign: "top" }}>
                      {fmtDateTime(log.createTime)}
                    </Td>
                    <Td mono style={{ verticalAlign: "top" }}>
                      {log.planNo ?? "—"}
                    </Td>
                    <Td mono style={{ verticalAlign: "top" }}>
                      {log.tableName}
                    </Td>
                    <Td style={{ verticalAlign: "top" }}>{log.operation}</Td>
                    <Td style={{ verticalAlign: "top", color: "var(--kx-fg-muted)" }}>
                      {log.ddlText.slice(0, 80)}
                    </Td>
                    <Td style={{ verticalAlign: "top" }}>{log.operator}</Td>
                    <Td style={{ verticalAlign: "top" }}>
                      <span
                        {...stylex.props(
                          styles.chip,
                          log.result === "SUCCESS" ? styles.chipSuccess : styles.chipDanger,
                        )}
                      >
                        {log.result}
                      </span>
                    </Td>
                  </Tr>
                ))}
              </TBody>
            </Table>
          )}
          {logsTotal > 0 && (
            <div {...stylex.props(styles.paginationRow)}>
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
            </div>
          )}
        </div>
        <div {...stylex.props(styles.note)}>
          kx_ddl_change_log 只追加——应用层仅 INSERT，成功失败均落行（含
          operator/checksum/duration_ms）。
        </div>
      </div>
    </TableDetailScaffold>
  );
}
