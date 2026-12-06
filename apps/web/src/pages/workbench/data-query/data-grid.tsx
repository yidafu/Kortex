// 动态列数据网格（§2-11-⑪ 列生成单点：columns = schema.columns.map(toColumnDef)；
// cells 按 dataType 格式化——布尔本地化 / 时间截断 / 多值逗号拆解转标签；
// 字典列 dictLabelsOf 解析挂账——现阶段原值直显）。
import type { DataRowsPage, DataSchemaColumn, DataRow } from "../runtime-client";
import { Button, Table, TBody, Td, Th, THead, Tr, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { cellValueOf, formatCell } from "./format-cell";

const styles = stylex.create({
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
  /** 行点击只读详情抽屉（路由布局方案 §6.1——全字段弹框，临时任务浮层承载） */
  onRowInspect?: (row: DataRow) => void;
}) {
  const { t } = useTranslation();
  const { columns, page, boolYes, boolNo, onOpenDetail, onRowInspect } = props;
  const rows = page?.items ?? [];
  return (
    <Table>
      <THead>
        <Tr>
          {columns.map((column) => (
            <Th key={column.columnName}>
              {columnLabelOf(column, t)}
              {column.queryable === false ? " ·" : ""}
            </Th>
          ))}
          {onOpenDetail !== undefined && <Th>{t("workbench.dataQuery.colActions")}</Th>}
        </Tr>
      </THead>
      <TBody>
        {rows.map((row) => (
          <Tr
            key={row.rowId}
            onClick={
              onRowInspect !== undefined
                ? () => {
                    onRowInspect(row);
                  }
                : undefined
            }
          >
            {columns.map((column) => (
              <Td key={column.columnName}>{renderCell({ column, row, boolYes, boolNo })}</Td>
            ))}
            {onOpenDetail !== undefined && (
              <Td>
                {renderActions({
                  row,
                  open: onOpenDetail,
                  label: t("workbench.dataQuery.openDetail"),
                })}
              </Td>
            )}
          </Tr>
        ))}
      </TBody>
    </Table>
  );
}
