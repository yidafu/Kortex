/**
 * 不透明业务键降级输入（D13 单门）：选项供给端口未注入时，选人/组织/区域类组件按
 * 业务键直填（code 直进出，选项解析归服务端）——不白屏、不造目录。
 */

import * as stylex from "@stylexjs/stylex";
import { FieldHint, Input } from "@kortex/ui";
import type { ReactNode } from "react";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { selectedCodes, valueToText } from "./shared";
import { widgetStyles } from "./widget-layout";

/** 单值不透明键输入（person/org/region 未注入端口时的降级形态） */
export function OpaqueKeyInput(ctx: WidgetRenderContext): ReactNode {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <div data-kx-widget="opaque-key" {...stylex.props(widgetStyles.column)}>
      <Input
        value={valueToText(value)}
        disabled={disabled}
        readOnly={readOnly}
        ariaLabel={field.label}
        onChange={onChange}
        onBlur={onBlur}
      />
      <FieldHint>{message("formRuntime.opaqueKeyHint")}</FieldHint>
    </div>
  );
}

/** 多值不透明键输入（person_multi/org_multi 降级形态：逗号分隔码串 ↔ 码数组） */
export function OpaqueKeyMultiInput(ctx: WidgetRenderContext): ReactNode {
  const { field, value, disabled, readOnly, onChange, onBlur } = ctx;
  const codes = selectedCodes(value);
  return (
    <div data-kx-widget="opaque-key-multi" {...stylex.props(widgetStyles.column)}>
      <Input
        value={codes.join(",")}
        disabled={disabled}
        readOnly={readOnly}
        ariaLabel={field.label}
        onChange={(raw) => {
          const next = raw
            .split(",")
            .map((code) => code.trim())
            .filter((code) => code !== "");
          onChange(next);
        }}
        onBlur={onBlur}
      />
      <FieldHint>{message("formRuntime.opaqueKeyHint")}</FieldHint>
    </div>
  );
}
