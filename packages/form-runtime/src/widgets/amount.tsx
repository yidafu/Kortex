/**
 * 金额（money 默认组件）：数值输入 + 币种语义（默认 CNY，M03 §2.3）；
 * widgetConfig.uppercase 开启人民币大写回显（纯展示，不参与提交）。
 */

import * as stylex from "@stylexjs/stylex";
import { FieldHint } from "@kortex/ui";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { message } from "../messages";
import { rmbUppercase } from "./rmb-uppercase";
import { NumberWidget } from "./number";
import { widgetStyles } from "./widget-layout";

export function AmountWidget(ctx: WidgetRenderContext) {
  const currency = typeof ctx.config?.currency === "string" ? ctx.config.currency : "CNY";
  const uppercase = ctx.widgetConfig?.uppercase === true;
  const numeric = typeof ctx.value === "number" ? ctx.value : Number(ctx.value);
  const hasValue = ctx.value !== null && ctx.value !== undefined && ctx.value !== "";
  return (
    <div data-kx-widget="amount-input" {...stylex.props(widgetStyles.column)}>
      <NumberWidget {...ctx} />
      <FieldHint>
        {message("formRuntime.currencyLabel", { currency })}
        {uppercase && Number.isFinite(numeric) && hasValue
          ? message("formRuntime.rmbUppercaseLabel", { text: rmbUppercase(numeric) })
          : ""}
      </FieldHint>
    </div>
  );
}
