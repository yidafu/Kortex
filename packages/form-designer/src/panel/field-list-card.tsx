/**
 * 字段清单 · 分节表壳（原仓 apps/web modeling/field-list-card.tsx 上提进包）：
 * tableSections 投影（主表 / 子表 / 孙表三级分节）+ fieldStats 统计标签 + 空态 +
 * 平台列脚注。R6 换轨：「存储类型 / NOT NULL」两列换轨为「绑定列」投影列（
 * 明细）。R13 块分节：blocks 供给时主表区按块目录分节呈现——节头
 * 块 title + 块操作（重命名 / 删除〔仅空块〕/ 上移 / 下移）；「未分组」节恒在尾部
 * （无块字段标红提示——Check13 发布预检，前端非权威）；「+ 内容块」入口挂未分组节头
 * （内联小表单）。受控回调词表：onSelect / onAdd / onMove / onRemove / onBlock* /
 * onFieldAssign（交互编排归 apps ModelingSplit，全部经 model/ 基元产出新 schema）。
 */

import { Button, Input, Panel, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import type { FormBlockDef, FormFieldDef } from "@kortex/form-runtime";
import { fieldStats, tableSections, type FieldPath } from "../model/field-tree";
import { blockGroups, type BlockFieldGroup } from "../model/blocks";
import { MAX_BLOCK_COLUMNS } from "../model/layout";
import type { FieldBinding } from "../model/binding";
import { FieldListSection } from "./field-list-section";
import { FieldListRow } from "./field-list-row";

const styles = stylex.create({
  footnote: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.7,
    marginTop: 10,
  },
  empty: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "8px 0 4px",
  },
  blockHead: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 6,
    margin: "14px 0 8px",
  },
  blockHeadFirst: { marginTop: 0 },
  blockTitle: { color: "var(--kx-fg)", fontSize: 12.5, fontWeight: 600 },
  blockCount: { color: "var(--kx-fg-muted)", fontSize: 12 },
  grow: { flex: 1 },
  warningHint: {
    color: "var(--kx-danger)",
    fontSize: 12,
  },
  headGrid: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "grid",
    fontSize: 11,
    gap: 8,
    gridTemplateColumns:
      "minmax(120px, 1.2fr) minmax(96px, 1fr) 88px 110px minmax(120px, 1fr) 56px minmax(96px, 1fr) 140px",
    paddingInline: 8,
  },
  inlineForm: { alignItems: "center", display: "flex", gap: 6 },
  inlineInput: { width: 160 },
});

export interface FieldListCardProps {
  fields: readonly FormFieldDef[];
  /** 选中路径（单选索引路径——key 跨层可重复）；null = 未选中 */
  selectedPath: FieldPath | null;
  /** 绑定清单（R6 绑定列投影数据源；未供给时绑定列回显「—」不标红） */
  bindings?: readonly FieldBinding[];
  /** 绑定列 PG 类型文案读取（ACTIVE 结构版本登记列；未供给只回显列名） */
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
  /** 内容块目录（未供给 = 未分块模式，渲染结构零变化）*/
  blocks?: readonly FormBlockDef[];
  /** 行点击选中 / 分节头点击 = 选中容器（Q-TC01-04 容器唯一入口） */
  onSelect: (path: FieldPath) => void;
  /** 打开 AddFieldDialog；parentPath null = 主表根 / 容器路径 = 添加列；块模式下携默认归属块 */
  onAdd: (parentPath: FieldPath | null, blockKey?: string | null) => void;
  /** 行内上移下移（moveAt ±1；首尾禁用边界） */
  onMove: (path: FieldPath, direction: -1 | 1) => void;
  /** 行内删除（removeAt + adjustAfterRemove 选中修正由 apps 编排） */
  onRemove: (path: FieldPath) => void;
  /** 新增块（apps 层 addBlock 编排；未挂回调时「+ 内容块」入口隐藏） */
  onBlockCreate?: (title: string) => void;
  /** 块重命名（renameBlock；键不可改） */
  onBlockRename?: (blockKey: string, title: string) => void;
  /** 块删除（removeBlock——仅空块，非空时钮禁用） */
  onBlockRemove?: (blockKey: string) => void;
  /** 块上移下移（reorderBlocks ±1；首尾禁用边界） */
  onBlockMove?: (blockKey: string, direction: -1 | 1) => void;
  /** 块栅格列数（1..3；未挂回调时列数选择器隐藏） */
  onBlockColumns?: (blockKey: string, columns: number) => void;
  /** 字段改归属（moveFieldToBlock；null = 移出块 → 未分组） */
  onFieldAssign?: (path: FieldPath, blockKey: string | null) => void;
}

export function FieldListCard({
  fields,
  selectedPath,
  bindings,
  columnTypeOf,
  blocks,
  onSelect,
  onAdd,
  onMove,
  onRemove,
  onBlockCreate,
  onBlockRename,
  onBlockRemove,
  onBlockMove,
  onBlockColumns,
  onFieldAssign,
}: FieldListCardProps): ReactNode {
  const stats = fieldStats(fields);
  const groups = blockGroups(fields, blocks);
  // 块分节接管主表区呈现（根级字段含子表容器——R13-d 容器整块）；子表 / 孙表分节照旧
  const tableOnly = groups !== null ? tableSections(fields).filter((s) => s.level > 0) : [];

  return (
    <Panel
      title="字段清单"
      hint={<Tag tone="muted">{`${stats.total} 个字段 · ${stats.tables} 个子表`}</Tag>}
    >
      {stats.total === 0 && (
        <div {...stylex.props(styles.empty)}>暂无字段——点击分节头「添加字段」开始建模</div>
      )}
      {groups === null ? (
        tableSections(fields).map((section, index) => (
          <FieldListSection
            key={section.containerKey ?? "__main__"}
            section={section}
            first={index === 0}
            selectedPath={selectedPath}
            bindings={bindings}
            columnTypeOf={columnTypeOf}
            onSelect={onSelect}
            onAdd={onAdd}
            onMove={onMove}
            onRemove={onRemove}
          />
        ))
      ) : (
        <>
          {groups.map((group, index) => (
            <BlockFieldSection
              key={group.block?.blockKey ?? "__ungrouped__"}
              group={group}
              first={index === 0}
              blocks={groups.flatMap((entry) => (entry.block !== null ? [entry.block] : []))}
              selectedPath={selectedPath}
              bindings={bindings}
              columnTypeOf={columnTypeOf}
              canCreateBlock={onBlockCreate !== undefined}
              onSelect={onSelect}
              onAdd={onAdd}
              onMove={onMove}
              onRemove={onRemove}
              onBlockRename={onBlockRename}
              onBlockRemove={onBlockRemove}
              onBlockMove={onBlockMove}
              onBlockColumns={onBlockColumns}
              onFieldAssign={onFieldAssign}
              onBlockCreate={onBlockCreate}
            />
          ))}
          {tableOnly.map((section) => (
            <FieldListSection
              key={section.containerKey ?? "__main__"}
              section={section}
              first={false}
              selectedPath={selectedPath}
              bindings={bindings}
              columnTypeOf={columnTypeOf}
              onSelect={onSelect}
              onAdd={onAdd}
              onMove={onMove}
              onRemove={onRemove}
            />
          ))}
        </>
      )}
      <div {...stylex.props(styles.footnote)}>
        kx_work_order 平台列为工单主表资产（ORDER 根），不进字段清单、不可绑定。
      </div>
    </Panel>
  );
}

/* ---------- 块分节（主表区；R13 呈现面——节头块操作 + 行归属列）---------- */

interface BlockFieldSectionProps {
  group: BlockFieldGroup;
  first: boolean;
  /** 全目录（归属块下拉选项源——sortNo 稳定序） */
  blocks: readonly FormBlockDef[];
  selectedPath: FieldPath | null;
  bindings?: readonly FieldBinding[];
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
  canCreateBlock: boolean;
  onSelect: (path: FieldPath) => void;
  onAdd: (parentPath: FieldPath | null, blockKey?: string | null) => void;
  onMove: (path: FieldPath, direction: -1 | 1) => void;
  onRemove: (path: FieldPath) => void;
  onBlockCreate?: (title: string) => void;
  onBlockRename?: (blockKey: string, title: string) => void;
  onBlockRemove?: (blockKey: string) => void;
  onBlockMove?: (blockKey: string, direction: -1 | 1) => void;
  onBlockColumns?: (blockKey: string, columns: number) => void;
  onFieldAssign?: (path: FieldPath, blockKey: string | null) => void;
}

function BlockFieldSection({
  group,
  first,
  blocks,
  selectedPath,
  bindings,
  columnTypeOf,
  canCreateBlock,
  onSelect,
  onAdd,
  onMove,
  onRemove,
  onBlockCreate,
  onBlockRename,
  onBlockRemove,
  onBlockMove,
  onBlockColumns,
  onFieldAssign,
}: BlockFieldSectionProps): ReactNode {
  const block = group.block;
  // 内联微态（重命名 / 增块小表单）——事件沿重置，零 effect setState
  const [renaming, setRenaming] = useState(false);
  const [renameValue, setRenameValue] = useState("");
  const [adding, setAdding] = useState(false);
  const [newTitle, setNewTitle] = useState("");

  const confirmRename = (): void => {
    if (block !== null && renameValue.trim() !== "") onBlockRename?.(block.blockKey, renameValue);
    setRenaming(false);
    setRenameValue("");
  };
  const confirmCreate = (): void => {
    if (newTitle.trim() !== "") onBlockCreate?.(newTitle.trim());
    setAdding(false);
    setNewTitle("");
  };
  const blockIndex =
    block !== null ? blocks.findIndex((entry) => entry.blockKey === block.blockKey) : -1;
  // 块空判据 = 节内无归属字段（blockFields 基元同语义——删除钮禁用态）
  const empty = block !== null && group.items.length === 0;

  return (
    <div>
      <div {...stylex.props(styles.blockHead, first && styles.blockHeadFirst)}>
        {block === null ? (
          <>
            <Tag tone="danger">未分组</Tag>
            <span {...stylex.props(styles.warningHint)}>
              未归属内容块——发布校验将拦截（以后端 Check13 为权威）
            </span>
          </>
        ) : renaming ? (
          <>
            <Tag tone="primary">块</Tag>
            <span {...stylex.props(styles.inlineForm)}>
              <Input
                value={renameValue}
                size="sm"
                ariaLabel="块名称"
                mono
                onChange={setRenameValue}
              />
              <Button size="sm" variant="primary" onClick={confirmRename}>
                确定
              </Button>
              <Button
                size="sm"
                variant="secondary"
                onClick={() => {
                  setRenaming(false);
                  setRenameValue("");
                }}
              >
                取消
              </Button>
            </span>
          </>
        ) : (
          <>
            <Tag tone="primary">块</Tag>
            <span {...stylex.props(styles.blockTitle)}>{block.title}</span>
          </>
        )}
        <span {...stylex.props(styles.blockCount)}>{`${group.items.length} 个字段`}</span>
        {block !== null && !renaming && onBlockColumns !== undefined && (
          <Select
            value={String(block.columns ?? 1)}
            size="sm"
            width={92}
            ariaLabel={`块列数 ${block.title}`}
            options={Array.from({ length: MAX_BLOCK_COLUMNS }, (_, index) => ({
              value: String(index + 1),
              label: `${index + 1} 列`,
            }))}
            onChange={(next) => onBlockColumns(block.blockKey, Number(next))}
          />
        )}
        <span {...stylex.props(styles.grow)} />
        {block !== null && !renaming && (
          <>
            <Button
              size="sm"
              variant="ghost"
              disabled={blockIndex <= 0}
              onClick={() => onBlockMove?.(block.blockKey, -1)}
            >
              上移
            </Button>
            <Button
              size="sm"
              variant="ghost"
              disabled={blockIndex < 0 || blockIndex === blocks.length - 1}
              onClick={() => onBlockMove?.(block.blockKey, 1)}
            >
              下移
            </Button>
            <Button
              size="sm"
              variant="ghost"
              onClick={() => {
                setRenaming(true);
                setRenameValue(block.title);
              }}
            >
              重命名
            </Button>
            <Button
              size="sm"
              variant="ghost"
              disabled={!empty}
              onClick={() => onBlockRemove?.(block.blockKey)}
            >
              删除
            </Button>
          </>
        )}
        {block === null &&
          (adding ? (
            <span {...stylex.props(styles.inlineForm)}>
              <Input
                value={newTitle}
                size="sm"
                ariaLabel="新块名称"
                placeholder="内容块名称"
                onChange={setNewTitle}
              />
              <Button size="sm" variant="primary" onClick={confirmCreate}>
                确定
              </Button>
              <Button
                size="sm"
                variant="secondary"
                onClick={() => {
                  setAdding(false);
                  setNewTitle("");
                }}
              >
                取消
              </Button>
            </span>
          ) : (
            canCreateBlock && (
              <Button size="sm" variant="secondary" onClick={() => setAdding(true)}>
                + 内容块
              </Button>
            )
          ))}
        <Button size="sm" variant="secondary" onClick={() => onAdd(null, block?.blockKey ?? null)}>
          添加字段
        </Button>
      </div>
      {group.items.length > 0 && (
        <>
          <div {...stylex.props(styles.headGrid)} aria-hidden="true">
            <span>键</span>
            <span>名称</span>
            <span>类型</span>
            <span>组件</span>
            <span>绑定列</span>
            <span>必填</span>
            <span>归属</span>
            <span>操作</span>
          </div>
          <div role="table" aria-label={block === null ? "未分组字段清单" : "内容块字段清单"}>
            {group.items.map((item, index) => (
              <FieldListRow
                key={item.path.join(".")}
                row={{ path: item.path, field: item.field, displayKey: item.field.key }}
                index={index}
                total={group.items.length}
                selected={selectedPath?.join(".") === item.path.join(".")}
                bindings={bindings}
                columnTypeOf={columnTypeOf}
                onSelect={onSelect}
                onMove={onMove}
                onRemove={onRemove}
                unassigned={block === null}
                assignSlot={
                  onFieldAssign === undefined ? undefined : (
                    <Select
                      value={item.field.group ?? ""}
                      size="sm"
                      ariaLabel={`归属块 ${item.field.key}`}
                      placeholder="未分组"
                      options={blocks.map((entry) => ({
                        value: entry.blockKey,
                        label: entry.title,
                      }))}
                      onChange={(next) => onFieldAssign(item.path, next === "" ? null : next)}
                    />
                  )
                }
              />
            ))}
          </div>
        </>
      )}
    </div>
  );
}
