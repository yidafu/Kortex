/**
 * 设计态字段构建与组件兼容性测试（D20 兼容集合查询规则的前端对齐；语义对照原仓
 * schema.test 6 用例——§2-6 测试要点矩阵 model/ 行。默认组件换轨 form-meta 单源：
 * defaultWidgetMapOf 产物注入，未声明维度回落终端兜底 input——FD4）。
 */
import { describe, expect, test } from "vitest";
import type { FormFieldDef, WidgetMeta } from "@kortex/form-runtime";
import { compatibleWidgets, createField, nextFieldKey } from "./schema";

function widget(
  overrides: Partial<WidgetMeta> & Pick<WidgetMeta, "widgetKey" | "dataTypes">,
): WidgetMeta {
  return {
    name: overrides.widgetKey,
    source: "BUILTIN",
    status: "ENABLED",
    ...overrides,
  };
}

const fields: FormFieldDef[] = [
  { key: "field_1", label: "F1", dataType: "string", widget: "input" },
  { key: "field_2", label: "F2", dataType: "string", widget: "input" },
];

describe("nextFieldKey", () => {
  test("按数量递增、跳过占用键（全树拍平域避撞）", () => {
    expect(nextFieldKey(fields)).toBe("field_3");
    expect(nextFieldKey([{ ...fields[0]!, key: "field_3" }, ...fields.slice(1)])).toBe("field_4");
    expect(nextFieldKey([])).toBe("field_1");
  });
});

describe("createField", () => {
  test("默认组件取 form-meta 映射该 dataType 维度；标签缺省带键名", () => {
    const created = createField({
      dataType: "money",
      fields,
      defaultWidgets: { money: "amount-input" },
    });
    expect(created.key).toBe("field_3");
    expect(created.widget).toBe("amount-input");
    expect(created.label).toBe("金额（field_3）");
    expect(created.fieldConfig).toEqual({});
    expect(created.children).toBeUndefined();
  });

  test("面板指定 widget 优先；未声明维度回落终端兜底 input", () => {
    const created = createField({ dataType: "enum", widget: "tree-select", fields });
    expect(created.widget).toBe("tree-select");
    expect(createField({ dataType: "enum", fields }).widget).toBe("input");
  });

  test("子表初始空列；可选要素按声明落键", () => {
    const subtable = createField({ dataType: "subtable", fields });
    expect(subtable.children).toEqual([]);
    const created = createField({
      dataType: "datetime",
      key: "expect_finish",
      label: "期望完成",
      required: true,
      dictKey: "",
      semanticRole: "deadline",
      fields,
    });
    expect(created.required).toBe(true);
    expect(created.semanticRole).toBe("deadline");
    expect("dictKey" in created ? created.dictKey : undefined).toBeUndefined();
    const plain = createField({ dataType: "string", fields });
    expect(plain.required).toBeUndefined();
    expect(plain.semanticRole).toBeUndefined();
  });
});

describe("compatibleWidgets（tech M03 §4.2 兼容集合查询三条件）", () => {
  const registry: WidgetMeta[] = [
    widget({ widgetKey: "input", dataTypes: ["string"] }),
    widget({ widgetKey: "select", dataTypes: ["enum"], dictStructure: null }),
    widget({ widgetKey: "tree-select", dataTypes: ["enum"], dictStructure: "TREE" }),
    widget({ widgetKey: "cascade-select", dataTypes: ["enum"], dictStructure: "FLAT" }),
    widget({ widgetKey: "disabled-select", dataTypes: ["enum"], status: "DISABLED" }),
  ];

  test("静态选项字段仅适用 dict_structure 为空的条目", () => {
    const result = compatibleWidgets(registry, { dataType: "enum", dictKey: undefined });
    expect(result.map((item) => item.widgetKey)).toEqual(["select"]);
  });

  test("TREE 字典字段：通用条目 ∪ TREE 条目（形态专用条目进出）", () => {
    const result = compatibleWidgets(
      registry,
      { dataType: "enum", dictKey: "fault" },
      { dictKey: "fault", structure: "TREE" },
    );
    expect(result.map((item) => item.widgetKey)).toEqual(["select", "tree-select"]);
  });

  test("停用条目不适用（ENABLED ∧ dataTypes ∋ dataType）", () => {
    const result = compatibleWidgets(registry, { dataType: "string" });
    expect(result.map((item) => item.widgetKey)).toEqual(["input"]);
  });
});
