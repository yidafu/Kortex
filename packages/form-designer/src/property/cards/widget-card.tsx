/**
 * 组件卡（§2-3 widget 行——原仓 property-panel.tsx:194-212 内联段升独立卡）：
 * compatibleWidgets 三条件兼容集选择（ENABLED ∧ dataTypes ∋ dataType ∧ dictStructure
 * 形态匹配——NULL 通用条目 ∪ 字段字典形态条目；静态选项字段仅 NULL 条目）。
 * dictKey 绑定 / 清空 → dictBinding 重算 → 兼容集即时重滤（形态专用条目进出）；
 * dataType 仅在 AddFieldDialog 新建时定、卡内不可改。FD4 form-meta 单源；
 * 空集呈现无可用提示（widgetNoneHint）。
 */

import { Select } from "@kortex/ui";
import type { ReactNode } from "react";
import { compatibleWidgets } from "../../model/schema";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

export function WidgetCard({ field, context, onChange }: PropertyCardProps): ReactNode {
  const dictBinding =
    field.dictKey !== undefined ? context.resolveDictStructure?.(field.dictKey) : undefined;
  const compatible = compatibleWidgets(context.widgets, field, dictBinding);
  const widgetName =
    context.widgets.find((item) => item.widgetKey === field.widget)?.name ?? field.widget;
  return (
    <CardShell title="组件" sectionKey="widget" summary={widgetName}>
      <CardRow label="组件">
        <Select
          value={field.widget}
          onChange={(next) => onChange({ widget: next })}
          ariaLabel="组件类型"
          placeholder="选择组件"
          options={compatible.map((widget) => ({ value: widget.widgetKey, label: widget.name }))}
        />
      </CardRow>
      {compatible.length === 0 && (
        <CardHint>无兼容组件：当前数据类型 / 字典形态无可选项。</CardHint>
      )}
    </CardShell>
  );
}
