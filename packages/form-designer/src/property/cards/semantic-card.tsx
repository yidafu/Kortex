/**
 * 业务语义标记 + 敏感级卡（§2-3 semantic 行；原仓 property-semantic-card.tsx 81 行承接）：
 * semanticRole 单值——deadline 与 computed 互斥，两处开关写同一字段；deadline 仅
 * datetime 字段有语义（42246 标记保存即校验；date 无时分精度不支撑催办），R4 消费链 =
 * 创建提取 → kx_work_order.deadline_at；sensitiveLevel 封闭四值（NONE 不落标记），
 * 下游 = M05 出口掩码判定 / M09 日志脱敏标记（设计态只标记不执行）。
 */

import { Select, Switch } from "@kortex/ui";
import type { ReactNode } from "react";
import type { SensitiveLevel } from "@kortex/form-runtime";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

/** 语义角色字面量（form-runtime 契约常量未入导出面白名单——值与 contract/schema 同源） */
const SEMANTIC_ROLE_DEADLINE = "deadline";

/** 敏感级封闭集（M03 §4.11：NONE 不落标记，中/高触发日志掩码与禁入流程变量） */
const SENSITIVE_LEVEL_OPTIONS: { value: SensitiveLevel; label: string }[] = [
  { value: "NONE", label: "无" },
  { value: "LOW", label: "低" },
  { value: "MEDIUM", label: "中" },
  { value: "HIGH", label: "高" },
];

export function SemanticCard({ field, onChange }: PropertyCardProps): ReactNode {
  const isDeadline = field.semanticRole === SEMANTIC_ROLE_DEADLINE;
  const deadlineSupported = field.dataType === "datetime";
  const sensitiveConfigured = field.sensitiveLevel !== undefined && field.sensitiveLevel !== "NONE";
  const sensitiveLabel = SENSITIVE_LEVEL_OPTIONS.find(
    (option) => option.value === (field.sensitiveLevel ?? "NONE"),
  )?.label;
  return (
    <>
      <CardShell
        title="业务语义"
        sectionKey="semantic.role"
        summary={isDeadline ? "截止时间" : "未配置"}
      >
        {deadlineSupported ? (
          <>
            <CardRow label="截止时间">
              <Switch
                checked={isDeadline}
                ariaLabel="截止时间标记"
                onChange={(checked) =>
                  onChange({ semanticRole: checked ? SEMANTIC_ROLE_DEADLINE : undefined })
                }
              />
            </CardRow>
            <CardHint>
              每表单至多一个截止时间标记（后端校验）；创建工单时提取为 deadline_at 权威列，
              发起写单后全链只读。与「计算字段」互斥。
            </CardHint>
          </>
        ) : (
          <CardHint>截止时间标记仅日期时间（datetime）字段有语义——时分精度支撑催办。</CardHint>
        )}
      </CardShell>
      <CardShell
        title="敏感级"
        sectionKey="semantic.sensitive"
        summary={sensitiveConfigured ? (sensitiveLabel ?? "未配置") : "未配置"}
      >
        <Select
          value={field.sensitiveLevel ?? "NONE"}
          onChange={(next) =>
            onChange({ sensitiveLevel: next === "NONE" ? undefined : (next as SensitiveLevel) })
          }
          ariaLabel="敏感级"
          placeholder="无"
          options={SENSITIVE_LEVEL_OPTIONS.map((option) => ({
            value: option.value,
            label: option.label,
          }))}
        />
        <CardHint>
          下游 = 节点出口掩码判定与日志写入侧脱敏标记；设计态只标记，不做脱敏执行。
        </CardHint>
      </CardShell>
    </>
  );
}
