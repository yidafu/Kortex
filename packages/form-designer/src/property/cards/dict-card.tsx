/**
 * 字典卡（§2-3 dict 段行——原仓 property-panel.tsx:214-266 内联段升卡）：dictKey 可空
 * 引用下拉 + 仅叶子开关。空值项「未设置」承载清空语义（trim 空串 → undefined 剔键，
 * 同 DictTypeSelect 先例）；目录外已存键原码回显（valueLabel 容错——补注入该项）。
 * 原仓「目录未供给降级手输 Input」分支不迁移（§7-10 裁——K2 平台宿主一律供给目录）。
 * 绑定后 options 卡退场 + widget 兼容集按形态过滤（表单域 §5.2 designer 行既定）。
 */

import { Select, Switch } from "@kortex/ui";
import type { ReactNode } from "react";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

export function DictCard({ field, context, onChange }: PropertyCardProps): ReactNode {
  const catalog = context.dictKeyOptions ?? [];
  // 目录外已存键容错回显：原码作为一个选项补入（valueLabel 容错，原仓 Select valueLabel 同语义）
  const knownValues = new Set(catalog.map((option) => option.value));
  const outOfCatalog =
    field.dictKey !== undefined && !knownValues.has(field.dictKey)
      ? [{ value: field.dictKey, label: field.dictKey }]
      : [];
  return (
    <CardShell title="字典" sectionKey="dict" summary={field.dictKey}>
      <CardRow label="字典">
        <Select
          value={field.dictKey ?? ""}
          onChange={(next) => {
            const nextDictKey = next.trim();
            // 空值项承载清空语义（可空引用——undefined 承载）
            onChange({ dictKey: nextDictKey === "" ? undefined : nextDictKey });
          }}
          ariaLabel="字典键"
          placeholder="未设置"
          options={[...catalog, ...outOfCatalog]}
        />
      </CardRow>
      <CardRow label="仅叶子">
        <Switch
          checked={field.dictLeafOnly === true}
          ariaLabel="仅末级可选"
          onChange={(checked) => onChange({ dictLeafOnly: checked })}
        />
      </CardRow>
      <CardHint>
        绑定字典后静态选项卡退场，选项数据运行时经字典接口拉取（M03 §2.4）——字典项数据
        不进设计器。FLAT 字典无叶子概念。
      </CardHint>
    </CardShell>
  );
}
