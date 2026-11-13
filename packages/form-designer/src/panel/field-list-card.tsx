/**
 * 字段清单 · 分节表壳（§2-7；原仓 apps/web modeling/field-list-card.tsx 上提进包）：
 * tableSections 投影（主表 / 子表 / 孙表三级分节）+ fieldStats 统计标签 + 空态 +
 * 平台列脚注。R6 换轨：「存储类型 / NOT NULL」两列换轨为「绑定列」投影列（§2-4 废止面
 * 明细）——绑定信息经 bindings 注入呈现（列名 + 未绑定标红；列 PG 类型经 columnTypeOf）。
 * 受控回调词表：onSelect / onAdd / onMove / onRemove（交互编排归 apps ModelingSplit，
 * 全部经 model/ 基元产出新树）。
 */

import { Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { fieldStats, tableSections, type FieldPath } from "../model/field-tree";
import type { FieldBinding } from "../model/binding";
import type { FormFieldDef } from "@kortex/form-runtime";
import { FieldListSection } from "./field-list-section";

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
});

export interface FieldListCardProps {
  fields: readonly FormFieldDef[];
  /** 选中路径（单选索引路径——key 跨层可重复）；null = 未选中 */
  selectedPath: FieldPath | null;
  /** 绑定清单（R6 绑定列投影数据源；未供给时绑定列回显「—」不标红） */
  bindings?: readonly FieldBinding[];
  /** 绑定列 PG 类型文案读取（ACTIVE 结构版本登记列；未供给只回显列名） */
  columnTypeOf?: (tableName: string, columnName: string) => string | null;
  /** 行点击选中 / 分节头点击 = 选中容器（Q-TC01-04 容器唯一入口） */
  onSelect: (path: FieldPath) => void;
  /** 打开 AddFieldDialog；parentPath null = 主表根 / 容器路径 = 添加列 */
  onAdd: (parentPath: FieldPath | null) => void;
  /** 行内上移下移（moveAt ±1；首尾禁用边界） */
  onMove: (path: FieldPath, direction: -1 | 1) => void;
  /** 行内删除（removeAt + adjustAfterRemove 选中修正由 apps 编排） */
  onRemove: (path: FieldPath) => void;
}

export function FieldListCard({
  fields,
  selectedPath,
  bindings,
  columnTypeOf,
  onSelect,
  onAdd,
  onMove,
  onRemove,
}: FieldListCardProps): ReactNode {
  const stats = fieldStats(fields);
  // A-P2-05：空子表 / 孙表分节照常渲染（分节头 + 「添加列」可达）——过滤空分节会让
  // 新建子表「无痕消失」且添加列入口不可达
  const sections = tableSections(fields);

  return (
    <Panel
      title="字段清单"
      hint={<Tag tone="muted">{`${stats.total} 个字段 · ${stats.tables} 个子表`}</Tag>}
    >
      {stats.total === 0 && (
        <div {...stylex.props(styles.empty)}>暂无字段——点击分节头「添加字段」开始建模</div>
      )}
      {sections.map((section, index) => (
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
      ))}
      <div {...stylex.props(styles.footnote)}>
        kx_work_order 平台列为工单主表资产（ORDER 根），不进字段清单、不可绑定。
      </div>
    </Panel>
  );
}
