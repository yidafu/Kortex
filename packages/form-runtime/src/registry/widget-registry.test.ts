import { describe, expect, it } from "vitest";
import { builtinRegistry, BUILTIN_WIDGETS, TERMINAL_WIDGET } from "./builtin-widgets";
import { defaultWidgetMapOf } from "./form-meta";
import { resolveWidget } from "./widget-registry";

/**
 * kx_form_widget BUILTIN seed 键集（kortex-design WidgetSeedCatalog.seeds 逐条对照——
 * 后端种子演进时本清单随契约对齐修订）。
 */
const SEED_KEYS = [
  "input",
  "textarea",
  "number-input",
  "amount-input",
  "switch",
  "date-picker",
  "datetime-picker",
  "radio-group",
  "radio-button",
  "select",
  "multi-select",
  "checkbox-group",
  "tree-select",
  "cascade-select",
  "multi-tree-select",
  "uploader",
  "rich-editor",
  "person-picker",
  "org-picker",
  "map-picker",
  "geolocation",
  "address-input",
  "region-cascader",
  "table-editor",
] as const;

describe("内置注册表", () => {
  it("BUILTIN 23 组件键 + table-editor = builtinRegistry 24 键（seed 目录 24 条一一同构）", () => {
    expect(Object.keys(BUILTIN_WIDGETS)).toHaveLength(23);
    expect(Object.keys(builtinRegistry)).toHaveLength(24);
    expect(Object.hasOwn(builtinRegistry, "table-editor")).toBe(true);
    expect(TERMINAL_WIDGET).toBe("input");
  });

  it("每个 BUILTIN 键都有真实现（组件矩阵完备）", () => {
    for (const [key, component] of Object.entries(builtinRegistry)) {
      expect(component, `widget ${key} 无实现`).toBeDefined();
    }
  });

  it("seed 目录键集与注册表键集一致（后端 WidgetSeedCatalog 同构）", () => {
    expect([...SEED_KEYS].sort()).toEqual(Object.keys(builtinRegistry).sort());
  });
});

describe("resolveWidget 降级链", () => {
  it("显式键直命中（无降级）", () => {
    const result = resolveWidget({ widget: "select", dataType: "enum" });
    expect(result.widgetKey).toBe("select");
    expect(result.degraded).toBe(false);
    expect(result.component).toBe(BUILTIN_WIDGETS.select);
  });

  it("未知键 → dataType 默认组件（form-meta 注入）", () => {
    const result = resolveWidget({
      widget: "custom-unknown",
      dataType: "date",
      defaultWidgets: { date: "date-picker" },
    });
    expect(result.widgetKey).toBe("date-picker");
    expect(result.degraded).toBe(true);
  });

  it("未注入默认映射 → input 终端兜底（离线不白屏）", () => {
    const result = resolveWidget({ widget: "custom-unknown", dataType: "date" });
    expect(result.widgetKey).toBe("input");
    expect(result.degraded).toBe(true);
  });

  it("原型链成员不命中（Object.hasOwn 防御，U10 minor-8）", () => {
    const result = resolveWidget({ widget: "constructor", dataType: "string" });
    expect(result.degraded).toBe(true);
    expect(result.widgetKey).toBe("input");
    expect(resolveWidget({ widget: "toString", dataType: "string" }).degraded).toBe(true);
    expect(resolveWidget({ widget: "valueOf", dataType: "string" }).degraded).toBe(true);
  });

  it("叠加注册表优先于内置；WeakMap 合并缓存命中复用", () => {
    const radioGroup = BUILTIN_WIDGETS["radio-group"]!;
    const input = BUILTIN_WIDGETS.input!;
    const overlay = { select: radioGroup };
    const a = resolveWidget({ widget: "select", dataType: "enum", registry: overlay });
    expect(a.component).toBe(radioGroup);
    const b = resolveWidget({ widget: "select", dataType: "enum", registry: overlay });
    expect(b.component).toBe(a.component);
    // 未注册键仍走内置
    expect(
      resolveWidget({ widget: "input", dataType: "string", registry: overlay }).component,
    ).toBe(input);
  });
});

describe("defaultWidgetMapOf（form-meta 真相投影）", () => {
  it("default_for 声明维度出键、null 不出键", () => {
    const map = defaultWidgetMapOf({
      dataTypes: [
        { dataType: "date", widgetKeys: ["date-picker"], defaultWidget: "date-picker" },
        { dataType: "geo_point", widgetKeys: ["map-picker"], defaultWidget: null },
        { dataType: "subtable", widgetKeys: ["table-editor"], defaultWidget: "table-editor" },
      ],
      widgets: [],
      validationRuleTypes: [],
    });
    expect(map).toEqual({ date: "date-picker", subtable: "table-editor" });
  });
});
