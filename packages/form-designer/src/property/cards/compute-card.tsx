/**
 * 计算卡（§2-3 compute 行；原仓 property-compute-card.tsx 89 行承接）：计算字段开关
 * （semanticRole = computed——与 deadline 单值互斥、同一写入位，onComputedChange 在卡内
 * 归一为 onChange({semanticRole}) patch，panel 统一落字段）+ computeScript（QuickJS
 * 唯一形态 evaluate(ctx)；ctx.<字段key> 读本表单其他字段、ctx.kx.* 平台白名单——前端
 * 不解释）+ 变量 chip 插入（直接追加 ctx.<key>，非 ${} 形态——原仓已修口径）。
 * 子表列不提供（汇总走 agg——挂载在 card-registry mount 承载）。计算全在服务端：
 * 渲染包组装时求值下发 data.computed，提交时重算为权威；渲染端计算字段只读。
 */

import { Switch, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

/** 语义角色字面量（form-runtime 契约常量未入导出面白名单——值与 contract/schema 同源） */
const SEMANTIC_ROLE_COMPUTED = "computed";

const styles = stylex.create({
  vars: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 5,
    marginTop: 6,
  },
  varsHint: { color: "var(--kx-fg-muted)", fontSize: 11 },
  varChip: {
    backgroundColor: "var(--kx-surface-2)",
    border: "1px solid var(--kx-border)",
    borderRadius: 4,
    color: "var(--kx-fg)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    padding: "1px 6px",
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 1 },
  },
});

export function ComputeCard({ field, context, onChange }: PropertyCardProps): ReactNode {
  const isComputed = field.semanticRole === SEMANTIC_ROLE_COMPUTED;
  const config = field.fieldConfig;
  const script = typeof config?.computeScript === "string" ? config.computeScript : "";
  // 变量候选 = 主表字段（除自身、非 subtable、非点分键）
  const varCandidates = context.fields
    .filter(
      (item) => item.key !== field.key && item.dataType !== "subtable" && !item.key.includes("."),
    )
    .map((item) => item.key);
  // 与 deadline 卡同一写入位：开关归一为 semanticRole 键级 patch（互斥由单值承载）
  const onComputedChange = (computed: boolean): void => {
    onChange({ semanticRole: computed ? SEMANTIC_ROLE_COMPUTED : undefined });
  };

  return (
    <CardShell title="计算">
      <CardRow label="计算字段">
        <Switch checked={isComputed} ariaLabel="计算字段" onChange={onComputedChange} />
      </CardRow>
      {isComputed && (
        <>
          <Textarea
            value={script}
            rows={5}
            mono
            ariaLabel="计算脚本"
            placeholder="function evaluate(ctx){ ... }"
            onChange={(next) => onChange({ fieldConfig: { computeScript: next || undefined } })}
          />
          <div {...stylex.props(styles.vars)}>
            <span {...stylex.props(styles.varsHint)}>插入变量：</span>
            {varCandidates.map((key) => (
              <button
                key={key}
                type="button"
                aria-label={`插入 ctx.${key}`}
                {...stylex.props(styles.varChip)}
                onClick={() => onChange({ fieldConfig: { computeScript: `${script}ctx.${key}` } })}
              >
                {`ctx.${key}`}
              </button>
            ))}
          </div>
        </>
      )}
      <CardHint>
        唯一形态 evaluate(ctx)；ctx.kx.* 为平台白名单函数。计算全在服务端求值（渲染包下发
        data.computed，提交时重算为权威）；渲染端计算字段只读。
      </CardHint>
    </CardShell>
  );
}
