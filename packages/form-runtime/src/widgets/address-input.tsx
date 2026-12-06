/**
 * 地址输入（address 默认组件）：文本地址；widgetConfig.geocodeEnabled 开启地理
 * 编码提示（坐标换算归服务端，前端零解释）。
 */

import * as stylex from "@stylexjs/stylex";
import { FieldHint, Input } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { valueToText } from "./shared";
import { widgetStyles } from "./widget-layout";

export function AddressInputWidget(ctx: WidgetRenderContext) {
  const { field, config, value, disabled, readOnly, onChange, onBlur } = ctx;
  const geocodeEnabled = ctx.widgetConfig?.geocodeEnabled === true;
  return (
    <div data-kx-widget="address-input" {...stylex.props(widgetStyles.column)}>
      <Input
        value={valueToText(value)}
        disabled={disabled}
        readOnly={readOnly}
        placeholder={field.placeholder}
        maxLength={config?.maxLength}
        ariaLabel={field.label}
        onChange={onChange}
        onBlur={onBlur}
      />
      {geocodeEnabled && <FieldHint>{message("formRuntime.geoEncodeHint")}</FieldHint>}
    </div>
  );
}
