/**
 * 校验规则卡（§2-3 validation 行；原仓 property-validation-card.tsx 133 行承接）：
 * 长度 / 数值区间 / 正则按 dataType 条件化出示 + 精度（decimal 0-18 / money 0-6）+
 * validateScript（无 dataType 门槛恒出）。条件化判据 = form-runtime DataTypeBehavior.family
 * （替代原 TEXTUAL / NUMERIC Set——表单域 §3.2-2 消费面）；规则间「与」组合。
 * R6 涟漪：precision 保留为运行时录入精度语义（normalize precisionOf 消费），列精度段
 * 由表建模器定。服务端 BusinessValidationRule 权威执行（42296）。
 */

import { Input, Textarea } from "@kortex/ui";
import type { ReactNode } from "react";
import { behaviorOf } from "@kortex/form-runtime";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

export function ValidationCard({ field, onChange }: PropertyCardProps): ReactNode {
  const config = field.fieldConfig;
  const family = behaviorOf(field).family;
  const showLength = family === "textual";
  const showRange = family === "numeric";
  const showPattern = family === "textual" || field.dataType === "enum";
  // 精度输入：decimal 0..18、money 0..6——运行时录入精度语义（列精度段归表建模器，R6）
  const showPrecision = field.dataType === "decimal" || field.dataType === "money";
  const precisionMax = field.dataType === "money" ? 6 : 18;
  const script = typeof config?.validateScript === "string" ? config.validateScript : "";
  // 折叠头摘要（§2-10 分节折叠）：已配置规则条数自证（折叠不藏配置）
  const ruleCount = (
    ["minLength", "maxLength", "min", "max", "pattern", "precision", "validateScript"] as const
  ).filter((key) => {
    const value = config?.[key];
    return value !== undefined && value !== "";
  }).length;

  const numberOf = (key: string): string => {
    const raw = config?.[key];
    return typeof raw === "number" ? String(raw) : "";
  };
  const numberPatch =
    (key: string) =>
    (next: string): void => {
      onChange({ fieldConfig: { [key]: next === "" ? undefined : Number(next) } });
    };

  return (
    <CardShell
      title="校验规则"
      sectionKey="validation"
      summary={ruleCount > 0 ? `${ruleCount} 条` : "未配置"}
    >
      {showLength && (
        <>
          <CardRow label="最小长度">
            <Input
              type="number"
              min={0}
              value={numberOf("minLength")}
              ariaLabel="最小长度"
              onChange={numberPatch("minLength")}
            />
          </CardRow>
          <CardRow label="最大长度">
            <Input
              type="number"
              min={1}
              max={255}
              value={numberOf("maxLength")}
              ariaLabel="最大长度"
              onChange={numberPatch("maxLength")}
            />
          </CardRow>
          <CardHint>string 长度上限 255（varchar(255)）。</CardHint>
        </>
      )}
      {showPrecision && (
        <CardRow label="小数位">
          <Input
            type="number"
            min={0}
            max={precisionMax}
            value={numberOf("precision")}
            ariaLabel="小数位数"
            onChange={numberPatch("precision")}
          />
        </CardRow>
      )}
      {showRange && (
        <>
          <CardRow label="最小值">
            <Input
              type="number"
              value={numberOf("min")}
              ariaLabel="最小值"
              onChange={numberPatch("min")}
            />
          </CardRow>
          <CardRow label="最大值">
            <Input
              type="number"
              value={numberOf("max")}
              ariaLabel="最大值"
              onChange={numberPatch("max")}
            />
          </CardRow>
        </>
      )}
      {showPattern && (
        <CardRow label="正则">
          <Input
            value={typeof config?.pattern === "string" ? config.pattern : ""}
            ariaLabel="正则表达式"
            mono
            placeholder="^\d{6}$"
            onChange={(next) => onChange({ fieldConfig: { pattern: next || undefined } })}
          />
        </CardRow>
      )}
      <Textarea
        value={script}
        rows={4}
        mono
        ariaLabel="自定义校验脚本"
        placeholder="function evaluate(ctx){ ... }"
        onChange={(next) => onChange({ fieldConfig: { validateScript: next || undefined } })}
      />
      <CardHint>
        脚本唯一形态 evaluate(ctx)，返回 false 即不通过；服务端权威执行（42296），渲染端
        仅录入体验。规则间「与」组合。
      </CardHint>
    </CardShell>
  );
}
