/**
 * 联动卡（§2-3 linkage 行；原仓 property-linkage-card.tsx 189 行承接）：单规则编辑器壳
 * + 非本编辑器形态只读保留分支。结构 = fieldConfig.linkage 数组（{target, effect,
 * condition}——target 恒本字段键）；条件节点与渲染端 ConditionNode 同构。
 * parse/serialize 纯函数承 model/linkage（parseCondition 失败 / 外指 target / 嵌套组 /
 * 候选外条件源 → ruleSummary 单行只读 + 移除钮，不误改）；类型化往返幂等（U10
 * critical-10）；行集量词缺省 some 显式落线。行键对齐迁事件回调 + useEffect 兜底（§2-9）。
 */

import { Button } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import type { FormFieldDef } from "@kortex/form-runtime";
import {
  draftToRule,
  operatorsFor,
  parseCondition,
  ruleSummary,
  type FieldCandidate,
  type LinkageEffect,
  type RuleDraft,
} from "../../model/linkage";
import { reconcileRowKeys } from "../../shared/row-key";
import { propertyCardStyles } from "../../shared/styles";
import { CardHint, CardShell, type PropertyCardProps } from "../property-card";
import { LinkageRuleEditor } from "./linkage-rule-editor";

/**
 * 字段候选：主表字段（除自身）+ 子表键（dataType=subtable，操作符面仅 EMPTY/NOT_EMPTY
 * ——行集有无语义）+ 子 / 孙表列点分路径 `父.子`（行集聚合条件源——运行时按 some/none/
 * every 量词对行集聚合求值〔缺省 some〕）。全走 flattenFields 投影语义，不另写遍历。
 */
function candidateFields(fields: readonly FormFieldDef[], selfKey: string): FieldCandidate[] {
  const out: FieldCandidate[] = [];
  const walk = (items: readonly FormFieldDef[], parent: string | null): void => {
    for (const field of items) {
      const path = parent === null ? field.key : `${parent}.${field.key}`;
      if (field.key !== selfKey || parent !== null) {
        out.push({ path, dataType: field.dataType, rowSet: parent !== null });
      }
      if (field.dataType === "subtable" && field.children?.length) {
        walk(field.children, path);
      }
    }
  };
  walk(fields, null);
  return out;
}

const styles = stylex.create({
  readonlyRule: {
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "grid",
    gap: 6,
    marginBottom: 8,
    padding: "8px 10px",
  },
  readonly: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    wordBreak: "break-all",
  },
});

export function LinkageCard({ field, context, onChange }: PropertyCardProps): ReactNode {
  const candidates = candidateFields(context.fields, field.key);
  const config = field.fieldConfig;
  const rawRules = Array.isArray(config?.linkage) ? (config.linkage as unknown[]) : [];
  // 行键（仅 React key）：增删 handler 事件回调内 reconcile 对齐（§2-9 处置）；失配帧
  // 确定性兜底键（换字段另有 panel 卡 key 重挂兜底）
  const [keyState, setKeyState] = useState<string[]>([]);
  const rowKeys =
    keyState.length === rawRules.length
      ? keyState
      : rawRules.map((_, index) => `ext-${field.key}-${rawRules.length}-${index}`);

  const writeRules = (rules: unknown[]): void => {
    onChange({ fieldConfig: { linkage: rules.length > 0 ? rules : undefined } });
  };
  const removeAt = (index: number): void => {
    setKeyState((prev) =>
      reconcileRowKeys(
        prev.filter((_, i) => i !== index),
        rawRules.length - 1,
      ),
    );
    writeRules(rawRules.filter((_, i) => i !== index));
  };
  const addRule = (): void => {
    setKeyState((prev) => reconcileRowKeys(prev, rawRules.length + 1));
    const first = candidates[0];
    writeRules([
      ...rawRules,
      draftToRule(
        field.key,
        {
          effect: "HIDE",
          conjunction: "AND",
          rows: first
            ? [
                {
                  field: first.path,
                  op: operatorsFor(first.dataType as Parameters<typeof operatorsFor>[0])[0] ?? "EQ",
                  value: "",
                },
              ]
            : [],
        },
        candidates,
      ),
    ]);
  };
  const patchRule = (index: number, patch: Partial<RuleDraft>): void => {
    const rules = rawRules.map((raw, i) => {
      if (i !== index) return raw;
      const rule = raw as Record<string, unknown>;
      const parsed = parseCondition(rule.condition);
      const current: RuleDraft = parsed ?? { effect: "HIDE", conjunction: "AND", rows: [] };
      return draftToRule(
        field.key,
        {
          effect: (patch.effect ??
            (rule.effect as LinkageEffect) ??
            current.effect) as LinkageEffect,
          conjunction: patch.conjunction ?? current.conjunction,
          rows: patch.rows ?? current.rows,
        },
        candidates,
      );
    });
    writeRules(rules);
  };

  return (
    <CardShell
      title="联动"
      sectionKey="linkage"
      summary={rawRules.length > 0 ? `${rawRules.length} 条` : "未配置"}
    >
      {rawRules.map((raw, index) => {
        const rule = raw as Record<string, unknown>;
        const parsed = parseCondition(rule.condition);
        // 候选外条件源（外指 target / 嵌套组 / 解析失败等非本编辑器形态）：只读保留不误改
        const editable =
          parsed !== null &&
          rule.target === field.key &&
          parsed.rows.every((row) => candidates.some((item) => item.path === row.field));
        if (!editable) {
          return (
            <div key={rowKeys[index] ?? `rule-${index}`} {...stylex.props(styles.readonlyRule)}>
              <div {...stylex.props(styles.readonly)}>
                {rule.target !== field.key ? "外指规则：" : "复杂规则："}
                {ruleSummary(rule.target, rule.effect, rule.condition)}
              </div>
              <Button size="sm" variant="danger" onClick={() => removeAt(index)}>
                移除该规则
              </Button>
            </div>
          );
        }
        return (
          <LinkageRuleEditor
            key={rowKeys[index] ?? `rule-${index}`}
            index={index}
            draft={{ ...parsed, effect: (rule.effect as LinkageEffect) ?? parsed.effect }}
            candidates={candidates}
            onPatch={(patch) => patchRule(index, patch)}
            onRemove={() => removeAt(index)}
          />
        );
      })}
      <div {...stylex.props(propertyCardStyles.row)}>
        <Button size="sm" variant="secondary" onClick={() => addRule()}>
          添加联动规则
        </Button>
      </div>
      <CardHint>
        条件形态与渲染端同构（字段 × 操作符 × 值，且/或单层组）；外指或解析失败的规则只读
        保留、可移除不误改。
      </CardHint>
    </CardShell>
  );
}
