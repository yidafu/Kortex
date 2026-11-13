/**
 * 地址输入（address 默认组件）：文本地址；widgetConfig.geocodeEnabled 开启地理
 * 编码提示（坐标换算归服务端，前端零解释）。
 */

import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { valueToText } from "./shared";

export function AddressInputWidget(ctx: WidgetRenderContext) {
  const { field, config, value, disabled, readOnly, onChange, onBlur } = ctx;
  const geocodeEnabled = ctx.widgetConfig?.geocodeEnabled === true;
  return (
    <span data-kx-widget="address-input">
      <input
        type="text"
        value={valueToText(value)}
        disabled={disabled}
        readOnly={readOnly}
        placeholder={field.placeholder}
        maxLength={config?.maxLength}
        aria-label={field.label}
        onChange={(event) => onChange(event.currentTarget.value)}
        onBlur={onBlur}
      />
      {geocodeEnabled && <span data-kx-hint="geocode">{message("formRuntime.geoEncodeHint")}</span>}
    </span>
  );
}
