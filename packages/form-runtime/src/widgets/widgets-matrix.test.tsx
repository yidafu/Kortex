import { describe, expect, it } from "vitest";
import { render, screen } from "@testing-library/react";
import { builtinRegistry } from "../registry/builtin-widgets";
import { defaultWidgetMapOf, type FormMetaAggregate } from "../registry/form-meta";
import { DATA_TYPE_BEHAVIORS } from "../behavior/data-type-behavior";
import { DATA_TYPES } from "../behavior/data-type";
import type { FormFieldDef } from "../contract/schema";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { fieldOf } from "../fixtures";

/** 渲染包形态的 widget 消费用例值（按 dataType 家族给可渲染值） */
const SAMPLE_VALUE: Record<string, unknown> = {
  string: "text",
  text: "text",
  integer: 3,
  decimal: 1.5,
  money: 9.9,
  boolean: true,
  date: "2026-11-12",
  datetime: "2026-11-12T10:00",
  enum: "a",
  enum_multi: ["a"],
  attachment: [{ fileKey: "k1", fileName: "f.txt" }],
  richtext: "<p>rich</p>",
  person: "p1",
  person_multi: ["p1"],
  org: "o1",
  org_multi: ["o1"],
  geo_point: { lng: 116.4, lat: 39.9, crs: "WGS84" },
  address: "某地址",
  region: "110000",
  subtable: [{ qty: 1 }],
};

/** 每 widget 至少一个适配 dataType 的用例（降级链消费面全键冒烟） */
const WIDGET_DATA_TYPES: Record<string, string[]> = {
  input: ["string"],
  textarea: ["text"],
  "number-input": ["integer", "decimal", "money"],
  "amount-input": ["money"],
  "address-input": ["address"],
  "person-picker": ["person", "person_multi"],
  "org-picker": ["org", "org_multi"],
  "region-cascader": ["region"],
  "map-picker": ["geo_point"],
  geolocation: ["geo_point"],
  switch: ["boolean"],
  select: ["enum"],
  "tree-select": ["enum"],
  "cascade-select": ["enum"],
  "radio-group": ["enum"],
  "radio-button": ["enum"],
  "multi-select": ["enum_multi"],
  "multi-tree-select": ["enum_multi"],
  "checkbox-group": ["enum_multi"],
  "date-picker": ["date"],
  "datetime-picker": ["datetime"],
  uploader: ["attachment"],
  "rich-editor": ["richtext"],
  "table-editor": ["subtable"],
};

function renderCtx(overrides: Partial<WidgetRenderContext>): WidgetRenderContext {
  const field = overrides.field ?? fieldOf({ key: "f", label: "字段F" });
  return {
    field,
    config: field.fieldConfig,
    widgetConfig: field.widgetConfig,
    value: undefined,
    disabled: false,
    readOnly: false,
    onChange: () => undefined,
    onBlur: () => undefined,
    ...overrides,
  };
}

describe("内置组件矩阵（每键 × 适配 dataType 全渲染冒烟）", () => {
  for (const [widgetKey, dataTypes] of Object.entries(WIDGET_DATA_TYPES)) {
    for (const dataType of dataTypes) {
      it(`${widgetKey} × ${dataType} 渲染不炸`, () => {
        const Widget = builtinRegistry[widgetKey]!;
        expect(Widget).toBeDefined();
        const field = fieldOf({
          key: "f",
          label: `字段-${widgetKey}`,
          dataType: dataType as FormFieldDef["dataType"],
          widget: widgetKey,
          children:
            widgetKey === "table-editor"
              ? [fieldOf({ key: "qty", label: "数量", dataType: "integer" })]
              : undefined,
          fieldConfig:
            dataType === "enum" || dataType === "enum_multi"
              ? {
                  options: [
                    { label: "A", value: "a" },
                    { label: "B", value: "b" },
                  ],
                }
              : undefined,
        });
        const { container } = render(
          <Widget {...renderCtx({ field, value: SAMPLE_VALUE[dataType] })} />,
        );
        expect(container.innerHTML).not.toBe("");
      });
    }
  }
});

describe("form-meta 默认映射 × 内置注册表降级链（矩阵消费面）", () => {
  it("form-meta dataTypes 全维度的默认键均命中内置注册表（或无声明跳级）", () => {
    // seed 目录默认声明（WidgetSeedCatalog default_for 逐条对照）
    const formMeta = {
      dataTypes: [
        { dataType: "string", widgetKeys: ["input"], defaultWidget: "input" },
        { dataType: "text", widgetKeys: ["textarea"], defaultWidget: "textarea" },
        { dataType: "integer", widgetKeys: ["number-input"], defaultWidget: "number-input" },
        { dataType: "decimal", widgetKeys: ["number-input"], defaultWidget: "number-input" },
        { dataType: "money", widgetKeys: ["amount-input"], defaultWidget: "amount-input" },
        { dataType: "boolean", widgetKeys: ["switch"], defaultWidget: "switch" },
        { dataType: "date", widgetKeys: ["date-picker"], defaultWidget: "date-picker" },
        { dataType: "datetime", widgetKeys: ["datetime-picker"], defaultWidget: "datetime-picker" },
        { dataType: "enum", widgetKeys: ["select", "tree-select"], defaultWidget: "select" },
        { dataType: "enum_multi", widgetKeys: ["multi-select"], defaultWidget: "multi-select" },
        { dataType: "attachment", widgetKeys: ["uploader"], defaultWidget: "uploader" },
        { dataType: "richtext", widgetKeys: ["rich-editor"], defaultWidget: "rich-editor" },
        { dataType: "person", widgetKeys: ["person-picker"], defaultWidget: "person-picker" },
        {
          dataType: "person_multi",
          widgetKeys: ["person-picker"],
          defaultWidget: "person-picker",
        },
        { dataType: "org", widgetKeys: ["org-picker"], defaultWidget: "org-picker" },
        { dataType: "org_multi", widgetKeys: ["org-picker"], defaultWidget: "org-picker" },
        { dataType: "geo_point", widgetKeys: ["map-picker"], defaultWidget: "map-picker" },
        { dataType: "address", widgetKeys: ["address-input"], defaultWidget: "address-input" },
        { dataType: "region", widgetKeys: ["region-cascader"], defaultWidget: "region-cascader" },
        { dataType: "subtable", widgetKeys: ["table-editor"], defaultWidget: "table-editor" },
      ],
      widgets: [],
      validationRuleTypes: [],
    } satisfies FormMetaAggregate;
    const defaults = defaultWidgetMapOf(formMeta);
    for (const dataType of DATA_TYPES) {
      const key = defaults[dataType];
      if (key === undefined) continue;
      expect(Object.hasOwn(builtinRegistry, key), `${dataType} 默认 ${key} 不在内置注册表`).toBe(
        true,
      );
    }
  });

  it("dataType 行为族与注册表 dataType 集对齐（DATA_TYPES 全量行为注册）", () => {
    for (const dataType of DATA_TYPES) {
      expect(DATA_TYPE_BEHAVIORS[dataType].family).toBeDefined();
    }
  });
});

describe("选择类组件选项消费", () => {
  it("select 静态选项渲染（字典优先/静态兜底）", () => {
    const Select = builtinRegistry.select!;
    render(
      <Select
        {...renderCtx({
          field: fieldOf({
            key: "s",
            label: "级别",
            dataType: "enum",
            fieldConfig: { options: [{ label: "高", value: "high" }] },
          }),
          value: "high",
        })}
      />,
    );
    const select = screen.getByLabelText("级别") as HTMLSelectElement;
    expect(select.value).toBe("high");
    expect(screen.getByRole("option", { name: "高" })).toBeDefined();
  });

  it("multi-select checkbox 清单勾选态", () => {
    const MultiSelect = builtinRegistry["multi-select"]!;
    render(
      <MultiSelect
        {...renderCtx({
          field: fieldOf({
            key: "m",
            label: "标签",
            dataType: "enum_multi",
            fieldConfig: {
              options: [
                { label: "A", value: "a" },
                { label: "B", value: "b" },
              ],
            },
          }),
          value: ["a"],
        })}
      />,
    );
    const checkbox = screen.getByRole("checkbox", { name: /A/ }) as HTMLInputElement;
    expect(checkbox.checked).toBe(true);
  });
});
