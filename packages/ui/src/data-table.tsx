// 数据表基线（UI 规范 §7 数据表 + 路由布局方案 §7.8：表头 surface-2 + 12 muted + 上下边框；
// 行分隔 border、hover surface-2；数值/时间右对齐 tabular-nums；空值「—」；关键列 mono；
// 加载保表头骨架行；空态 Empty；横向溢出表格内滚动；操作列固定最右）。
// 结构与单元格样式单源 = table.tsx 封装表格件（列驱动模型在此，单元格语义在彼）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { Empty } from "./empty";
import { Table, TBody, Td, Th, THead, Tr } from "./table";

const styles = stylex.create({
  mono: {
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
  },
  none: {
    color: "var(--kx-fg-muted)",
  },
  skeletonBlock: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 4,
    height: 12,
    width: "70%",
  },
  cellActions: {
    display: "flex",
    gap: 10,
    justifyContent: "flex-end",
    whiteSpace: "nowrap",
  },
});

export interface DataTableColumn<T> {
  /** 列标识（React key；亦作缺省取值字段名） */
  key: string;
  label: string;
  align?: "left" | "right";
  width?: number | string;
  /** 键名/业务号列：mono 字体（可复制由消费方在 render 内包 CopyKey 等） */
  mono?: boolean;
  /** 自定义单元格；缺省取 (row as Record<string, unknown>)[key]，undefined/null/"" → 「—」 */
  render?: (row: T) => ReactNode;
}

export interface DataTableProps<T> {
  columns: readonly DataTableColumn<T>[];
  rows: readonly T[];
  rowKey: (row: T) => string;
  /** 加载态：保留表头 + 骨架行 */
  loading?: boolean;
  /** 空态文案；缺省「暂无数据」（筛选无结果由页面给「清空筛选」文案） */
  empty?: ReactNode;
  emptyAction?: ReactNode;
  onRowClick?: (row: T) => void;
  /** 行尾操作列（固定最右；提供后追加一列，header = actionsLabel） */
  rowActions?: (row: T) => ReactNode;
  actionsLabel?: string;
  ariaLabel?: string;
}

function cellValue<T>(row: T, col: DataTableColumn<T>): ReactNode {
  const raw = (row as Record<string, unknown>)[col.key];
  if (raw === undefined || raw === null || raw === "") {
    return <span {...stylex.props(styles.none)}>—</span>;
  }
  return String(raw);
}

const SKELETON_ROWS = 5;

export function DataTable<T>({
  columns,
  rows,
  rowKey,
  loading = false,
  empty = "暂无数据",
  emptyAction,
  onRowClick,
  rowActions,
  actionsLabel = "操作",
  ariaLabel = "数据表",
}: DataTableProps<T>) {
  const colCount = columns.length + (rowActions !== undefined ? 1 : 0);
  return (
    <Table ariaLabel={ariaLabel}>
      <THead>
        <Tr>
          {columns.map((col) => (
            <Th
              key={col.key}
              align={col.align}
              mono={col.mono}
              style={col.width !== undefined ? { width: col.width } : undefined}
            >
              {col.label}
            </Th>
          ))}
          {rowActions !== undefined && <Th align="right">{actionsLabel}</Th>}
        </Tr>
      </THead>
      <TBody>
        {loading &&
          Array.from({ length: SKELETON_ROWS }, (_, r) => (
            <Tr key={`skeleton-${r}`}>
              {Array.from({ length: colCount }, (_, c) => (
                <Td key={c}>
                  <div {...stylex.props(styles.skeletonBlock)} />
                </Td>
              ))}
            </Tr>
          ))}
        {!loading && rows.length === 0 && (
          <Tr>
            <Td colSpan={colCount}>
              <Empty text={empty} action={emptyAction} />
            </Td>
          </Tr>
        )}
        {!loading &&
          rows.map((row, idx) => {
            const last = idx === rows.length - 1;
            return (
              <Tr
                key={rowKey(row)}
                onClick={
                  onRowClick !== undefined
                    ? () => {
                        onRowClick(row);
                      }
                    : undefined
                }
              >
                {columns.map((col) => (
                  <Td key={col.key} align={col.align} mono={col.mono} bottomBorder={!last}>
                    {col.render !== undefined ? col.render(row) : cellValue(row, col)}
                  </Td>
                ))}
                {rowActions !== undefined && (
                  <Td bottomBorder={!last}>
                    <div {...stylex.props(styles.cellActions)}>{rowActions(row)}</div>
                  </Td>
                )}
              </Tr>
            );
          })}
      </TBody>
    </Table>
  );
}
