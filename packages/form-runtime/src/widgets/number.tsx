import type { WidgetRenderContext } from "../contract/widget-contract";

function numberStepOf(ctx: WidgetRenderContext): string {
  if (ctx.field.dataType === "integer") return "1";
  if (ctx.field.dataType === "money") return "0.01";
  return "0.000001";
}

export function NumberWidget(ctx: WidgetRenderContext) {
  const { field, config, value, disabled, readOnly, onChange, onBlur } = ctx;
  return (
    <input
      type="number"
      step={numberStepOf(ctx)}
      min={config?.min}
      max={config?.max}
      value={value === null || value === undefined ? "" : String(value)}
      disabled={disabled}
      readOnly={readOnly}
      placeholder={field.placeholder}
      aria-label={field.label}
      data-kx-widget="number-input"
      onChange={(event) => {
        const raw = event.currentTarget.value;
        onChange(raw === "" ? null : Number(raw));
      }}
      onBlur={onBlur}
    />
  );
}
