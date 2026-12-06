/**
 * 默认值卡（§2-3 default 行；原仓 property-default-card.tsx 151 行承接）：静态默认值
 * 按 dataType 三形态收敛输入（数值系 number Input valueAsNumber / 布尔三态 Select /
 * 其余 Input；多值字段逗号分隔串录入、数组形态仅用于回读回显）+ 默认值脚本
 * defaultValueScript（唯一形态 evaluate(ctx)——服务端 QuickJS 求值 P3.2，前端不解释）。
 * 清空剔键（patchConfig 收口）。消费：渲染端 initialValues 兜底初值 + 发布校验 #9。
 * 挂载退场集（attachment / geo_point / subtable）在 card-registry mount 承载。
 */

import { Input, Select, Textarea } from "@kortex/ui";
import type { ReactNode } from "react";
import { behaviorOf } from "@kortex/form-runtime";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

/** 多值形态（逗号分隔串录入——码值数组仅用于回读回显，defaultTextOf 逗号连接） */
const CODE_MULTI = new Set<string>(["enum_multi", "person_multi", "org_multi"]);

/** 任意默认值原值 → 输入框回显串（多值数组逗号连接；null/undefined/布尔显示空） */
function defaultTextOf(raw: unknown): string {
  if (Array.isArray(raw)) return raw.map(String).join(",");
  if (raw === undefined || raw === null || typeof raw === "boolean") return "";
  return String(raw);
}

/** 码值 / 文本默认值占位提示按 dataType 收敛（多值字典优先，日期系给格式样例） */
function defaultPlaceholder(dataType: string): string {
  if (CODE_MULTI.has(dataType)) return "码值，多个以逗号分隔";
  if (dataType === "date") return "2026-01-01";
  if (dataType === "datetime") return "2026-01-01T09:00:00+08:00";
  if (dataType === "enum" || dataType === "person" || dataType === "org" || dataType === "region") {
    return "存储码值";
  }
  return "字段默认值";
}

export function DefaultCard({ field, onChange }: PropertyCardProps): ReactNode {
  const config = field.fieldConfig;
  const raw = config?.defaultValue;
  const script = typeof config?.defaultValueScript === "string" ? config.defaultValueScript : "";
  const family = behaviorOf(field).family;
  const isMulti = CODE_MULTI.has(field.dataType);

  const configured =
    raw !== undefined ||
    (typeof config?.defaultValueScript === "string" && config.defaultValueScript !== "");

  return (
    <CardShell title="默认值" sectionKey="default" summary={configured ? "已配置" : "未配置"}>
      {family === "numeric" ? (
        <CardRow label="默认值">
          <Input
            type="number"
            value={defaultTextOf(raw)}
            ariaLabel="默认值"
            onChange={(next) =>
              onChange({ fieldConfig: { defaultValue: next === "" ? undefined : Number(next) } })
            }
          />
        </CardRow>
      ) : family === "boolean" ? (
        <CardRow label="默认状态">
          <Select
            value={typeof raw === "boolean" ? String(raw) : ""}
            onChange={(next) =>
              onChange({ fieldConfig: { defaultValue: next === "" ? undefined : next === "true" } })
            }
            ariaLabel="默认值"
            placeholder="无默认"
            options={[
              { value: "true", label: "开启（true）" },
              { value: "false", label: "关闭（false）" },
            ]}
          />
        </CardRow>
      ) : (
        <CardRow label={isMulti ? "默认码值" : "默认值"}>
          <Input
            value={defaultTextOf(raw)}
            ariaLabel="默认值"
            placeholder={defaultPlaceholder(field.dataType)}
            onChange={(next) => onChange({ fieldConfig: { defaultValue: next || undefined } })}
          />
        </CardRow>
      )}
      <CardHint>
        {isMulti
          ? "多选字段默认值以逗号分隔录入；渲染端按数组形态归一兜底初值。"
          : "字段无值时的初值兜底；消费链 = 渲染端 initialValues（同形态归一）。"}
      </CardHint>
      <Textarea
        value={script}
        rows={4}
        mono
        ariaLabel="默认值脚本"
        placeholder="function evaluate(ctx){ ... }"
        onChange={(next) => onChange({ fieldConfig: { defaultValueScript: next || undefined } })}
      />
      <CardHint>
        {
          "唯一形态 function evaluate(ctx){ ... }；服务端 QuickJS 求值（P3.2），前端零表达式引擎不解释；清空即移除。"
        }
      </CardHint>
    </CardShell>
  );
}
