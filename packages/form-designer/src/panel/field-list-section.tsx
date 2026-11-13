/**
 * 分节块（§2-7；原仓 apps/web modeling/field-list-section.tsx 上提进包——DataTable
 * 换语义行网格）：分节头容器选择 / 添加入口 + 行渲染 + 行内上移下移删除。
 * Q-TC01-04：子表 / 孙表容器字段本体不进分节行，分节头 = 容器唯一选中入口（aggRules
 * 等容器级配置经右栏可达），选中态 aria-pressed 回显；主表分节头无点选（容器为根）。
 * 键盘可达：行 role=button + Enter/Space 语义；行内操作钮容器 stopPropagation 防选中
 * 误触（原仓 canvas / 分节表同款纪律）。展示键带容器点分前缀（devices.device_no）。
 */

import { Button, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { KeyboardEvent, ReactNode } from "react";
import { dataTypeLabel } from "../model/schema";
import type { FieldPath, FieldRow, TableSection } from "../model/field-tree";
import type { FieldBinding } from "../model/binding";

/** 分节级别色调（0 主表 primary / 1 子表 violet / 2 孙表 warning） */
const LEVEL_TONES = ["primary", "violet", "warning"] as const;
const LEVEL_LABELS = ["主表", "子表", "孙表"] as const;

const styles = stylex.create({
  sectionHead: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    margin: "14px 0 8px",
  },
  sectionHeadFirst: { marginTop: 0 },
  containerButton: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 6,
    borderWidth: 1,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    gap: 6,
    height: 28,
    paddingInline: 8,
    ":hover": { borderColor: "var(--kx-border-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 1 },
  },
  containerButtonActive: { borderColor: "var(--kx-primary)", color: "var(--kx-primary)" },
  containerKey: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  grow: { flex: 1 },
  head: {
    display: "grid",
    gap: 8,
    gridTemplateColumns:
      "minmax(120px, 1.2fr) minmax(96px, 1fr) 88px 110px minmax(120px, 1fr) 56px 128px",
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    fontSize: 11,
    paddingInline: 8,
  },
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
  muted: { color: "var(--kx-fg-muted)" },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  ops: { display: "flex", gap: 2 },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12, padding: "8px 0 4px" },
});

export interface FieldListSectionProps {
  section: TableSection;
  first: boolean;
  selectedPath: FieldPath | null;
  bindings?: readonly FieldBinding[];
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
  onSelect: (path: FieldPath) => void;
  onAdd: (parentPath: FieldPath | null) => void;
  onMove: (path: FieldPath, direction: -1 | 1) => void;
  onRemove: (path: FieldPath) => void;
}

export function FieldListSection({
  section,
  first,
  selectedPath,
  bindings,
  columnTypeOf,
  onSelect,
  onAdd,
  onMove,
  onRemove,
}: FieldListSectionProps): ReactNode {
  const levelLabel = LEVEL_LABELS[section.level];
  // Q-TC01-04：容器字段本体不进分节行，分节头即其唯一选择入口；选中态回显
  const containerPath = section.containerPath;
  const containerSelected =
    containerPath !== null && selectedPath?.join(".") === containerPath.join(".");
  const bindingOf = (fieldKey: string): FieldBinding | undefined =>
    bindings?.find((binding) => binding.fieldKey === fieldKey);
  const bindingText = (row: FieldRow): ReactNode => {
    const binding = bindingOf(row.field.key);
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
  };

  const rowKeyDown =
    (path: FieldPath) =>
    (event: KeyboardEvent<HTMLDivElement>): void => {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        onSelect(path);
      }
    };

  return (
    <div>
      <div {...stylex.props(styles.sectionHead, first && styles.sectionHeadFirst)}>
        {containerPath !== null ? (
          <button
            type="button"
            aria-pressed={containerSelected}
            title={`选中容器字段 ${section.containerKey ?? ""}（aggRules 等容器级配置在右栏编辑）`}
            {...stylex.props(
              styles.containerButton,
              containerSelected && styles.containerButtonActive,
            )}
            onClick={() => onSelect(containerPath)}
          >
            <Tag tone={LEVEL_TONES[section.level]}>{levelLabel}</Tag>
            <span {...stylex.props(styles.containerKey)}>{section.containerKey}</span>
          </button>
        ) : (
          <Tag tone={LEVEL_TONES[section.level]}>{levelLabel}</Tag>
        )}
        <span {...stylex.props(styles.muted)}>{`${section.rows.length} 列`}</span>
        <span {...stylex.props(styles.grow)} />
        <Button size="sm" variant="secondary" onClick={() => onAdd(section.containerPath)}>
          {section.level === 0 ? "添加字段" : "添加列"}
        </Button>
      </div>
      {section.rows.length > 0 && (
        <>
          <div {...stylex.props(styles.head)} aria-hidden="true">
            <span>键</span>
            <span>名称</span>
            <span>类型</span>
            <span>组件</span>
            <span>绑定列</span>
            <span>必填</span>
            <span>操作</span>
          </div>
          <div role="table" aria-label={`${levelLabel}字段清单`}>
            {section.rows.map((row, index) => {
              const selected = selectedPath?.join(".") === row.path.join(".");
              return (
                <div
                  key={row.path.join(".")}
                  role="button"
                  tabIndex={0}
                  aria-label={`字段 ${row.field.label}`}
                  aria-pressed={selected}
                  {...stylex.props(styles.row, selected && styles.rowSelected)}
                  onClick={() => onSelect(row.path)}
                  onKeyDown={rowKeyDown(row.path)}
                >
                  <span {...stylex.props(styles.rowKey)}>
                    {row.parentKey !== undefined && (
                      <span {...stylex.props(styles.rowKeyParent)}>{`${row.parentKey}. `}</span>
                    )}
                    {row.field.key}
                  </span>
                  <span>{row.field.label}</span>
                  <span {...stylex.props(styles.mono)}>{dataTypeLabel(row.field.dataType)}</span>
                  <span {...stylex.props(styles.mono)}>{row.field.widget}</span>
                  {bindingText(row)}
                  <span>
                    {row.field.required === true ? (
                      <Tag tone="warning">必填</Tag>
                    ) : (
                      <span {...stylex.props(styles.muted)}>—</span>
                    )}
                  </span>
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
                      disabled={index === section.rows.length - 1}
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
            })}
          </div>
        </>
      )}
      {section.rows.length === 0 && section.level > 0 && (
        <div {...stylex.props(styles.empty)}>空分节——点击「添加列」新建第一列</div>
      )}
    </div>
  );
}
