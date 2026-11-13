/**
 * 联动单规则编辑器（linkage-card 的 per-rule 局部段；原仓 property-linkage-rule.tsx
 * 199 行承接，消费 model/linkage 纯函数段）：效果 × 且/或组合 × 条件行（字段 × 操作符 ×
 * 值）。操作符 = operatorsFor(dataType)（渲染端注册表同源、K2 注册表已剔除 BETWEEN——
 * 双值形态不提供单值输入面）；行集候选（点分路径）出示量词 Segmented，缺省 some。
 */

import { Button, Input, Segmented, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import type { RowQuantifier } from "@kortex/form-runtime";
import {
  EFFECT_OPTIONS,
  operatorsFor,
  type CondRow,
  type ConditionOperator,
  type FieldCandidate,
  type LinkageEffect,
  type RuleDraft,
} from "../../model/linkage";

const styles = stylex.create({
  rule: {
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "grid",
    gap: 6,
    marginBottom: 8,
    padding: "8px 10px",
  },
  ruleHead: { alignItems: "center", display: "flex", gap: 8, flexWrap: "wrap" },
  condRow: { display: "grid", gap: 6, gridTemplateColumns: "1.1fr 0.9fr 1fr auto" },
  quantRow: { alignItems: "center", display: "flex", gap: 8, marginTop: 6 },
  lead: { color: "var(--kx-fg-muted)", fontSize: 12, flex: "none" },
  effectBox: { flex: "none", width: 108 },
});

/** 效果文案（EFFECT_OPTIONS labelKey 的包内 zh-CN 内联——i18n 键登记归主会话收口批） */
const EFFECT_LABELS: Record<LinkageEffect, string> = {
  HIDE: "隐藏",
  SHOW: "显示",
  DISABLE: "禁用（只读）",
  ENABLE: "可编辑",
  REQUIRED: "条件必填",
};

export function LinkageRuleEditor(props: {
  index: number;
  draft: RuleDraft;
  candidates: readonly FieldCandidate[];
  onPatch: (patch: Partial<RuleDraft>) => void;
  onRemove: () => void;
}): ReactNode {
  const { index, draft, candidates, onPatch, onRemove } = props;
  const no = index + 1;
  const effectOptions = EFFECT_OPTIONS.map((option) => ({
    value: option.value as string,
    label: EFFECT_LABELS[option.value] ?? option.value,
  }));
  return (
    <div {...stylex.props(styles.rule)}>
      <div {...stylex.props(styles.ruleHead)}>
        <span {...stylex.props(styles.lead)}>当满足条件时</span>
        <div {...stylex.props(styles.effectBox)}>
          <Select
            value={draft.effect}
            onChange={(next) => onPatch({ effect: next as LinkageEffect })}
            ariaLabel={`联动效果 ${no}`}
            options={effectOptions}
          />
        </div>
        <span {...stylex.props(styles.lead)}>组合</span>
        <Segmented
          value={draft.conjunction}
          onChange={(next) => onPatch({ conjunction: next })}
          ariaLabel={`条件组合 ${no}`}
          size="sm"
          options={[
            { label: "且", value: "AND" },
            { label: "或", value: "OR" },
          ]}
        />
        <Button size="sm" variant="ghost" onClick={onRemove}>
          删除
        </Button>
      </div>
      {draft.rows.map((row, rowIndex) => {
        const rowNo = `${no}-${rowIndex + 1}`;
        const targetField = candidates.find((item) => item.path === row.field);
        const ops = operatorsFor(
          (targetField?.dataType ?? "string") as Parameters<typeof operatorsFor>[0],
        );
        const patchRows = (patchRow: Partial<CondRow> | null): CondRow[] =>
          patchRow === null
            ? draft.rows.filter((_, i) => i !== rowIndex)
            : draft.rows.map((r, i) => (i === rowIndex ? { ...r, ...patchRow } : r));
        return (
          <div key={rowIndex}>
            <div {...stylex.props(styles.condRow)}>
              <Select
                value={row.field}
                onChange={(next) => {
                  // 换条件源：操作符重置为新源注册表首位（越界回落 EQ）
                  const nextOps = operatorsFor(
                    (candidates.find((item) => item.path === next)?.dataType ??
                      "string") as Parameters<typeof operatorsFor>[0],
                  );
                  onPatch({
                    rows: draft.rows.map((r, i) =>
                      i === rowIndex ? { field: next, op: nextOps[0] ?? "EQ", value: "" } : r,
                    ),
                  });
                }}
                ariaLabel={`联动条件字段 ${rowNo}`}
                options={candidates.map((item) => ({ value: item.path, label: item.path }))}
              />
              <Select
                value={row.op}
                onChange={(next) => onPatch({ rows: patchRows({ op: next as ConditionOperator }) })}
                ariaLabel={`联动条件操作符 ${rowNo}`}
                options={ops.map((op) => ({ value: op, label: op }))}
              />
              <Input
                value={row.value}
                ariaLabel={`联动条件值 ${rowNo}`}
                placeholder="条件值（集合类以逗号分隔）"
                onChange={(next) => onPatch({ rows: patchRows({ value: next }) })}
              />
              <Button size="sm" variant="ghost" onClick={() => onPatch({ rows: patchRows(null) })}>
                删行
              </Button>
            </div>
            {targetField?.rowSet === true && (
              <div {...stylex.props(styles.quantRow)}>
                <Tag tone="violet">行集</Tag>
                <Segmented
                  value={row.quantifier ?? "some"}
                  onChange={(next) =>
                    onPatch({ rows: patchRows({ quantifier: next as RowQuantifier }) })
                  }
                  ariaLabel={`行集量词 ${rowNo}`}
                  size="sm"
                  options={[
                    { label: "存在行满足", value: "some" },
                    { label: "无行满足", value: "none" },
                    { label: "每行都满足", value: "every" },
                  ]}
                />
              </div>
            )}
          </div>
        );
      })}
      <div>
        <Button
          size="sm"
          variant="secondary"
          onClick={() => {
            const first = candidates[0];
            const ops = operatorsFor(
              (first?.dataType ?? "string") as Parameters<typeof operatorsFor>[0],
            );
            onPatch({
              rows: [...draft.rows, { field: first?.path ?? "", op: ops[0] ?? "EQ", value: "" }],
            });
          }}
        >
          添加条件行
        </Button>
      </div>
    </div>
  );
}
