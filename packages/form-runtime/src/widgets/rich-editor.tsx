/**
 * 富文本编辑器（richtext 默认组件，headless 形态）：编辑 = textarea（HTML 源文本）；
 * 只读 = 白名单消毒后 HTML 直显（sanitize.ts，XSS 白名单属渲染端 FE §10）。
 * 可视化编辑器由应用层经叠加注册表注入。
 */

import type { WidgetRenderContext } from "../contract/widget-contract";
import { sanitizeRichText } from "../sanitize";
import { valueToText } from "./shared";

export function RichEditorWidget(ctx: WidgetRenderContext) {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  if (readOnly || disabled) {
    return (
      <div
        data-kx-widget="rich-editor"
        // 白名单消毒后直显（DOMPurify）——脚注见 sanitize.ts
        dangerouslySetInnerHTML={{ __html: sanitizeRichText(valueToText(value)) }}
      />
    );
  }
  return (
    <textarea
      rows={6}
      value={valueToText(value)}
      disabled={disabled}
      readOnly={readOnly}
      placeholder={field.placeholder}
      aria-label={field.label}
      data-kx-widget="rich-editor"
      onChange={(event) => onChange(event.currentTarget.value)}
      onBlur={onBlur}
    />
  );
}
