/**
 * 内置 widget 组件（headless 语义 HTML 形态）。
 *
 * K2 口径（C5 批）：视觉组件归应用层经叠加注册表注入（E11），本目录内置实现只承担
 * 行为与值契约——受控值进出 / disabled·readOnly / aria-label；零 stylex、零 CSS、
 * 零 @kortex/ui 依赖。行为对齐原仓 widgets/ 同名组件（冻结基线）。
 */

import type { WidgetRenderContext } from "../contract/widget-contract";
import { valueToText } from "./shared";

/* ---------- 文本类 ---------- */

export function InputWidget(ctx: WidgetRenderContext) {
  const { field, config, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <input
      type="text"
      value={valueToText(value)}
      disabled={disabled}
      readOnly={readOnly}
      placeholder={field.placeholder}
      maxLength={config?.maxLength}
      aria-label={field.label}
      data-kx-widget="input"
      onChange={(event) => onChange(event.currentTarget.value)}
      onBlur={onBlur}
    />
  );
}
