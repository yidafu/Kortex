/**
 * 字段行（分节表 / 块分节共用行网格——field-list-section 原行标记上提共用）：
 * role=button + Enter/Space 键盘可达，行内操作钮容器 stopPropagation 防选中误触。
 * 块模式扩展（R13 §4.14.1 呈现面）：assignSlot 渲染「归属」列（八列网格）；unassigned
 * 标红（Check13 发布预检——前端非权威，后端校验链权威）。
 */

import { Button, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { KeyboardEvent, ReactNode } from "react";
import { dataTypeLabel } from "../model/schema";
import type { FieldBinding } from "../model/binding";
import type { FieldPath, FieldRow } from "../model/field-tree";

const styles = stylex.create({
  row: {
    alignItems: "center",
    borderColor: "transparent",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    cursor: "pointer",
    display: "grid",
    fontSize: 12.5,
    gap: 8,
    gridTemplateColumns:
      "minmax(120px, 1.2fr) minmax(96px, 1fr) 88px 110px minmax(120px, 1fr) 56px 128px",
    paddingBlock: 5,
    paddingInline: 8,
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -1 },
  },
  // 块模式八列网格（归属列插于必填与操作之间）——模板字面量内联（StyleX 纪律：create 内禁常量引用）
  rowWithAssign: {
    gridTemplateColumns:
      "minmax(120px, 1.2fr) minmax(96px, 1fr) 88px 110px minmax(120px, 1fr) 56px minmax(96px, 1fr) 128px",
  },
  rowSelected: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "var(--kx-primary)",
  },
  rowKey: {
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  rowKeyParent: { color: "var(--kx-fg-muted)" },
  labelCell: {
    alignItems: "center",
    display: "flex",
    gap: 6,
    minWidth: 0,
    overflow: "hidden",
  },
  muted: { color: "var(--kx-fg-muted)" },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  ops: { display: "flex", gap: 2 },
  assignCell: { display: "flex", minWidth: 0 },
});

export interface FieldListRowProps {
  row: FieldRow;
  /** 同级行序（上移禁用边界） */
  index: number;
  /** 同级行总数（下移禁用边界） */
  total: number;
  selected: boolean;
  bindings?: readonly FieldBinding[];
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
  onSelect: (path: FieldPath) => void;
  onMove: (path: FieldPath, direction: -1 | 1) => void;
  onRemove: (path: FieldPath) => void;
  /** 块归属选择器槽（块模式主表行——渲染进「归属」列，八列网格） */
  assignSlot?: ReactNode;
  /** 未归属警示标（未分组节行；文案注明后端 Check13 为权威） */
  unassigned?: boolean;
}

export function FieldListRow({
  row,
  index,
  total,
  selected,
  bindings,
  columnTypeOf,
  onSelect,
  onMove,
  onRemove,
  assignSlot,
  unassigned,
}: FieldListRowProps): ReactNode {
  const rowKeyDown = (event: KeyboardEvent<HTMLDivElement>): void => {
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      onSelect(row.path);
    }
  };
  const binding = bindings?.find((entry) => entry.fieldKey === row.field.key);
  const bindingNode = (() => {
    if (binding === undefined) {
      // 绑定数据未供给时回显「—」（不标红——完备性呈现归 storage 卡 / ReadinessCard）
      return bindings === undefined ? (
        <span {...stylex.props(styles.muted)}>—</span>
      ) : (
        <Tag tone="danger">未绑定</Tag>
      );
    }
    const pgType = columnTypeOf?.(binding.tableName, binding.columnName);
    return (
      <span {...stylex.props(styles.mono)}>
        {pgType !== undefined && pgType !== null
          ? `${binding.columnName} · ${pgType}`
          : binding.columnName}
      </span>
    );
  })();

  return (
    <div
      role="button"
      tabIndex={0}
      aria-label={`字段 ${row.field.label}`}
      aria-pressed={selected}
      {...stylex.props(
        styles.row,
        assignSlot !== undefined && styles.rowWithAssign,
        selected && styles.rowSelected,
      )}
      onClick={() => onSelect(row.path)}
      onKeyDown={rowKeyDown}
    >
      <span {...stylex.props(styles.rowKey)}>
        {row.parentKey !== undefined && (
          <span {...stylex.props(styles.rowKeyParent)}>{`${row.parentKey}. `}</span>
        )}
        {row.field.key}
      </span>
      <span {...stylex.props(styles.labelCell)}>
        {row.field.label}
        {unassigned === true && <Tag tone="danger">未归属</Tag>}
      </span>
      <span {...stylex.props(styles.mono)}>{dataTypeLabel(row.field.dataType)}</span>
      <span {...stylex.props(styles.mono)}>{row.field.widget}</span>
      {bindingNode}
      <span>
        {row.field.required === true ? (
          <Tag tone="warning">必填</Tag>
        ) : (
          <span {...stylex.props(styles.muted)}>—</span>
        )}
      </span>
      {assignSlot !== undefined && (
        <div
          {...stylex.props(styles.assignCell)}
          onClick={(event) => event.stopPropagation()}
          onKeyDown={(event) => event.stopPropagation()}
        >
          {assignSlot}
        </div>
      )}
      {/* 操作钮容器 stopPropagation：点击操作不触发行选中（键盘可达同款纪律） */}
      <div
        {...stylex.props(styles.ops)}
        onClick={(event) => event.stopPropagation()}
        onKeyDown={(event) => event.stopPropagation()}
      >
        {/* 按钮可见文本即可达名（ui Button 无 ariaLabel 位——行内查询经 within 收窄） */}
        <Button
          size="sm"
          variant="ghost"
          disabled={index === 0}
          onClick={() => onMove(row.path, -1)}
        >
          上移
        </Button>
        <Button
          size="sm"
          variant="ghost"
          disabled={index === total - 1}
          onClick={() => onMove(row.path, 1)}
        >
          下移
        </Button>
        <Button size="sm" variant="ghost" onClick={() => onRemove(row.path)}>
          删除
        </Button>
      </div>
    </div>
  );
}
