/**
 * 汇总配置卡（§2-3 agg 行；原仓 property-agg-card.tsx 149 行 + shared/agg-rules.ts 承接）：
 * 仅 dataType=subtable 渲染（挂载在 card-registry mount 承载）——列合计/均值等五函数
 * → 主表字段；source 支持孙表列 `孙表键.列`。线格式解析 parseAggRules（fn 归一大写、
 * 脏行剔除）；空集剔键（patchConfig 收口）。提交时服务端重算为权威值，前端不解释求值。
 */

import { Button, Select } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import type { FormFieldDef } from "@kortex/form-runtime";
import { reconcileRowKeys } from "../../shared/row-key";
import { parseAggRules, type AggRule } from "../../shared/agg-rules";
import { propertyCardStyles } from "../../shared/styles";
import { CardHint, CardShell, type PropertyCardProps } from "../property-card";

/** 聚合函数值域（与后端 FormAggKeys.FNS 同集，M07 §4.10——封闭不开放注册） */
const AGG_FNS = ["SUM", "AVG", "COUNT", "MAX", "MIN"] as const;

const AGG_FN_LABELS: Record<string, string> = {
  SUM: "求和",
  AVG: "平均",
  COUNT: "计数",
  MAX: "最大",
  MIN: "最小",
};

const styles = stylex.create({
  row: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 6,
    marginTop: 6,
    minWidth: 0,
  },
  select: { flex: 1, minWidth: 0 },
  arrow: { color: "var(--kx-fg-muted)", flex: "none" },
});

export function AggCard({ field, context, onChange }: PropertyCardProps): ReactNode {
  const rules = parseAggRules(field.fieldConfig);
  // 行键（仅 React key）：增删 handler 事件回调内 reconcile 对齐（§2-9 处置）；失配帧
  // 确定性兜底键（换字段另有 panel 卡 key 重挂兜底）
  const [keyState, setKeyState] = useState<string[]>([]);
  const rowKeys =
    keyState.length === rules.length
      ? keyState
      : rules.map((_, index) => `ext-${field.key}-${rules.length}-${index}`);
  // 仅子表容器渲染（§2-3 挂载条件——与 card-registry mount 双保险）
  if (field.dataType !== "subtable") return null;

  const write = (next: AggRule[]): void => {
    onChange({ fieldConfig: { aggRules: next.length > 0 ? next : undefined } });
  };
  const patchRule = (index: number, patch: Partial<AggRule>): void => {
    write(rules.map((rule, i) => (i === index ? { ...rule, ...patch } : rule)));
  };
  const removeRule = (index: number): void => {
    setKeyState((prev) =>
      reconcileRowKeys(
        prev.filter((_, i) => i !== index),
        rules.length - 1,
      ),
    );
    write(rules.filter((_, i) => i !== index));
  };
  const addRule = (): void => {
    setKeyState((prev) => reconcileRowKeys(prev, rules.length + 1));
    write([
      ...rules,
      { fn: "SUM", source: ownColumns[0]?.key ?? "", target: mainFields[0]?.key ?? "" },
    ]);
  };

  // 源列候选 = 本子表列（非 subtable children）∪ 孙表列点分路径 `孙表键.列`
  const ownColumns = (field.children ?? []).filter((child) => child.dataType !== "subtable");
  const grandColumns = (field.children ?? [])
    .filter((child) => child.dataType === "subtable")
    .flatMap((child) => (child.children ?? []).map((grand) => `${child.key}.${grand.key}`));
  // 目标候选 = 主表字段（非 subtable、非点分、除本子表）
  const mainFields = context.fields.filter(
    (item) => item.key !== field.key && item.dataType !== "subtable" && !item.key.includes("."),
  );

  const sourceOptions = [
    ...ownColumns.map((column) => ({
      value: column.key,
      label: column.label !== "" ? column.label : column.key,
    })),
    ...grandColumns.map((path) => ({ value: path, label: path })),
  ];
  const targetOptions = mainFields.map((main: FormFieldDef) => ({
    value: main.key,
    label: main.label !== "" ? main.label : main.key,
  }));

  const firstRule = rules[0];
  return (
    <CardShell
      title="汇总"
      sectionKey="agg"
      summary={
        firstRule !== undefined
          ? `${AGG_FN_LABELS[firstRule.fn] ?? firstRule.fn} → ${firstRule.target}`
          : "未配置"
      }
    >
      {rules.map((rule, index) => (
        <div key={rowKeys[index] ?? `agg-${index}`} {...stylex.props(styles.row)}>
          <div {...stylex.props(styles.select)}>
            <Select
              value={rule.fn}
              onChange={(next) => patchRule(index, { fn: next })}
              ariaLabel="聚合函数"
              options={AGG_FNS.map((fn) => ({ value: fn, label: AGG_FN_LABELS[fn] ?? fn }))}
            />
          </div>
          <div {...stylex.props(styles.select)}>
            <Select
              value={rule.source}
              onChange={(next) => patchRule(index, { source: next })}
              ariaLabel="来源列"
              options={sourceOptions}
            />
          </div>
          <span aria-hidden="true" {...stylex.props(styles.arrow)}>
            →
          </span>
          <div {...stylex.props(styles.select)}>
            <Select
              value={rule.target}
              onChange={(next) => patchRule(index, { target: next })}
              ariaLabel="目标主表字段"
              options={targetOptions}
            />
          </div>
          <Button size="sm" variant="ghost" onClick={() => removeRule(index)}>
            删除
          </Button>
        </div>
      ))}
      <div {...stylex.props(propertyCardStyles.row)}>
        <Button size="sm" variant="secondary" onClick={() => addRule()}>
          添加汇总规则
        </Button>
      </div>
      <CardHint>
        提交时服务端按规则重算为权威值（前端不解释求值）；源列可选孙子表列（孙表键.列）。
      </CardHint>
    </CardShell>
  );
}
