// 动态列数据网格（§2-11-⑪ 列生成单点：columns = schema.columns.map(toColumnDef)；
// cells 按 dataType 格式化——布尔本地化 / 时间截断 / 多值逗号拆解转标签；
// 字典列 dictLabelsOf 解析挂账——现阶段原值直显）。
import type { DataRowsPage, DataSchemaColumn, DataRow } from "../runtime-client";
import { Button, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { cellValueOf, formatCell } from "./format-cell";

const styles = stylex.create({
  table: { borderCollapse: "collapse", fontSize: 12.5, width: "100%" },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontWeight: 400,
    padding: "6px 10px",
    textAlign: "left",
    whiteSpace: "nowrap",
  },
  td: { borderBottom: "1px solid var(--kx-border)", color: "var(--kx-fg)", padding: "6px 10px" },
  labels: { display: "flex", flexWrap: "wrap", gap: 4 },
});

/** 列头标签（固定列族 dataQuery.fixed.* 同名对齐——BE 不内嵌中文，i18n 键解析单点） */
export function columnLabelOf(column: DataSchemaColumn, t: (key: string) => string): string {
  if (column.label !== undefined && column.label !== "") return column.label;
  if (column.fieldKey === undefined || column.fieldKey === null || column.fieldKey === "") {
    const fixed = t(`workbench.dataQuery.fixed.${column.columnName}`);
    if (!fixed.startsWith("workbench.")) return fixed;
  }
  return column.columnName;
}

function renderCell(props: {
  column: DataSchemaColumn;
  row: DataRow;
  boolYes: string;
  boolNo: string;
}): ReactNode {
  const { column, row, boolYes, boolNo } = props;
  const view = formatCell(column, cellValueOf(row, column.columnName), boolYes, boolNo);
  if (view.tokens.length === 0) return <span style={{ color: "var(--kx-fg-muted)" }}>—</span>;
  if (view.kind === "labels" && view.tokens.length > 1) {
    return (
      <span {...stylex.props(styles.labels)}>
        {view.tokens.map((token, index) => (
          <Tag key={`${token}-${index}`} tone="muted">
            {token}
          </Tag>
        ))}
      </span>
    );
  }
  return <span>{view.tokens.join(" / ")}</span>;
}

/** 详情操作格（仅主表行渲染——子 / 孙行无 businessKey 走空格） */
function renderActions(props: {
  row: DataRow;
  open: (businessKey: string) => void;
  label: string;
}): ReactNode {
  const businessKey = props.row.businessKey;
  if (businessKey === undefined || businessKey === "") return null;
  return (
    <Button size="sm" variant="ghost" onClick={() => props.open(businessKey)}>
      {props.label}
    </Button>
  );
}

export function DataGrid(props: {
  columns: readonly DataSchemaColumn[];
  page: DataRowsPage | undefined;
  boolYes: string;
  boolNo: string;
  /** WB5 入口接线：行「详情」跳转 /workbench/orders/$businessKey（businessKey 在场行渲染）；
   *  未传入不渲染操作列（主表行才携 businessKey——子 / 孙行走 mainRowId 归属） */
  onOpenDetail?: (businessKey: string) => void;
}) {
  const { t } = useTranslation();
  const { columns, page, boolYes, boolNo, onOpenDetail } = props;
  const rows = page?.items ?? [];
  return (
    <table {...stylex.props(styles.table)}>
      <thead>
        <tr>
          {columns.map((column) => (
            <th key={column.columnName} {...stylex.props(styles.th)}>
              {columnLabelOf(column, t)}
              {column.queryable === false ? " ·" : ""}
            </th>
          ))}
          {onOpenDetail !== undefined && (
            <th {...stylex.props(styles.th)}>{t("workbench.dataQuery.colActions")}</th>
          )}
        </tr>
      </thead>
      <tbody>
        {rows.map((row) => (
          <tr key={row.rowId}>
            {columns.map((column) => (
              <td key={column.columnName} {...stylex.props(styles.td)}>
                {renderCell({ column, row, boolYes, boolNo })}
              </td>
            ))}
            {onOpenDetail !== undefined && (
              <td {...stylex.props(styles.td)}>
                {renderActions({
                  row,
                  open: onOpenDetail,
                  label: t("workbench.dataQuery.openDetail"),
                })}
              </td>
            )}
          </tr>
        ))}
      </tbody>
    </table>
  );
}
