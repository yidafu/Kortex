/**
 * configSchema 动态段测试（§2-10-4⑫ 五步机制锚）：DynamicForm 值变更经 onChange({widgetConfig})
 * 上抛（stableText 收口在 panel）/ key=`${field.key}:${field.widget}` 强制重挂防串值
 * （换字段重挂后显新字段现值，不残留）。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { ConfigSchemaSegment } from "./config-schema-segment";
import type { FormFieldDef, WidgetMeta } from "@kortex/form-runtime";

const WIDGET_META: WidgetMeta = {
  widgetKey: "configurable",
  name: "可配组件",
  dataTypes: ["string"],
  source: "BUILTIN",
  status: "ENABLED",
  configSchema: {
    type: "object",
    properties: { prefix: { type: "string", title: "前缀" } },
  },
};

function fieldOf(key: string, widgetConfig?: Record<string, unknown>): FormFieldDef {
  return { key, label: "标题", dataType: "string", widget: "configurable", widgetConfig };
}

describe("ConfigSchemaSegment（E13 动态段）", () => {
  test("widget 未声明 configSchema：不渲染（挂载闸）", () => {
    const { container } = render(
      <ConfigSchemaSegment
        field={fieldOf("title")}
        context={{ formKey: "repair", widgets: [], fields: [] }}
        onChange={vi.fn()}
      />,
    );
    expect(container).toBeEmptyDOMElement();
  });

  test("现值回显：data.main = field.widgetConfig（五步机制第 ③ 步）", () => {
    render(
      <ConfigSchemaSegment
        field={fieldOf("title", { prefix: "REP" })}
        context={{ formKey: "repair", widgets: [WIDGET_META], fields: [] }}
        onChange={vi.fn()}
      />,
    );
    expect((screen.getByLabelText("前缀") as HTMLInputElement).value).toBe("REP");
  });

  test("值变更经 onChange({widgetConfig}) 上抛（整对象替换通道——指纹比对在 panel）", () => {
    const onChange = vi.fn();
    render(
      <ConfigSchemaSegment
        field={fieldOf("title")}
        context={{ formKey: "repair", widgets: [WIDGET_META], fields: [] }}
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByLabelText("前缀"), { target: { value: "REP" } });
    expect(onChange).toHaveBeenCalledWith(
      expect.objectContaining({ widgetConfig: expect.objectContaining({ prefix: "REP" }) }),
    );
  });

  test("换字段强制重挂防串值：key=`${field.key}:${field.widget}`——新字段现值替换，不残留旧值", () => {
    const first = fieldOf("title", { prefix: "AAA" });
    const view = render(
      <ConfigSchemaSegment
        field={first}
        context={{ formKey: "repair", widgets: [WIDGET_META], fields: [first] }}
        onChange={vi.fn()}
      />,
    );
    expect((screen.getByLabelText("前缀") as HTMLInputElement).value).toBe("AAA");
    // 同组件实例换字段（React key 变化 → DynamicForm 整体重置为新字段现值）
    const second = fieldOf("other", { prefix: "BBB" });
    view.rerender(
      <ConfigSchemaSegment
        field={second}
        context={{ formKey: "repair", widgets: [WIDGET_META], fields: [second] }}
        onChange={vi.fn()}
      />,
    );
    expect((screen.getByLabelText("前缀") as HTMLInputElement).value).toBe("BBB");
  });
});
