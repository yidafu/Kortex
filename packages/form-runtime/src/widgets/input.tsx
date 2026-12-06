/**
 * 内置 widget 组件（@kortex/ui 基线组件形态）。
 *
 * K2 口径（2026-12-06 基础组件单源裁定）：内置实现直接消费 @kortex/ui 原语——视觉基线
 * 随 ui 单点演进，本目录只承担行为与值契约（受控值进出 / disabled·readOnly / aria-label /
 * data-kx-widget 钩子）。行为对齐原仓 widgets/ 同名组件（冻结基线）。
 */

import { Input } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { valueToText } from "./shared";

/* ---------- 文本类 ---------- */

export function InputWidget(ctx: WidgetRenderContext) {
  const { field, config, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <Input
      value={valueToText(value)}
      disabled={disabled}
      readOnly={readOnly}
      placeholder={field.placeholder}
      maxLength={config?.maxLength}
      ariaLabel={field.label}
      data-kx-widget="input"
      onChange={onChange}
      onBlur={onBlur}
    />
  );
}
