/**
 * 组件卡测试（§2-3 widget 行——compatibleWidgets 三条件兼容集）：空集呈现无可用提示 /
 * dictKey 绑定 → 兼容集即时重滤（形态专用条目进出）。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { WidgetCard } from "./widget-card";
import type { DictBinding } from "../../model/schema";
import type { FormFieldDef, WidgetMeta } from "@kortex/form-runtime";

function widget(
  overrides: Partial<WidgetMeta> & Pick<WidgetMeta, "widgetKey" | "name" | "dataTypes">,
): WidgetMeta {
  return { source: "BUILTIN", status: "ENABLED", ...overrides };
}

const WIDGETS: WidgetMeta[] = [
  widget({ widgetKey: "input", name: "单行输入", dataTypes: ["string"] }),
  widget({ widgetKey: "select", name: "下拉选择", dataTypes: ["enum"], dictStructure: null }),
  widget({
    widgetKey: "tree-select",
    name: "树形选择",
    dataTypes: ["enum"],
    dictStructure: "TREE",
  }),
];

function renderCard(props: {
  field: FormFieldDef;
  resolveDictStructure?: (dictKey: string) => DictBinding | undefined;
}): { onChange: ReturnType<typeof vi.fn> } {
  const onChange = vi.fn();
  render(
    <WidgetCard
      field={props.field}
      context={{
        formKey: "repair",
        widgets: WIDGETS,
        fields: [props.field],
        resolveDictStructure: props.resolveDictStructure,
      }}
      onChange={onChange}
    />,
  );
  return { onChange };
}

describe("WidgetCard（兼容集——D20 三条件）", () => {
  test("string 字段仅通用条目可选；占位项外单条目（选择回传 {widget}）", () => {
    const { onChange } = renderCard({
      field: { key: "t", label: "标题", dataType: "string", widget: "input" },
    });
    const select = screen.getByLabelText("组件类型") as HTMLSelectElement;
    expect([...select.options].map((option) => option.value)).toEqual(["", "input"]);
    fireEvent.change(select, { target: { value: "input" } });
    expect(onChange).toHaveBeenCalledWith(expect.objectContaining({ widget: "input" }));
  });

  test("空集呈现无可用提示（widgetNoneHint 语义锚）", () => {
    renderCard({ field: { key: "t", label: "标题", dataType: "money", widget: "amount" } });
    expect(screen.getByText(/无兼容组件/)).toBeTruthy();
  });

  test("绑 TREE 字典 → 兼容集即时重滤（NULL 通用条目 ∪ 形态匹配条目）", () => {
    renderCard({
      field: { key: "t", label: "分类", dataType: "enum", widget: "select", dictKey: "tree_dict" },
      resolveDictStructure: () => ({ dictKey: "tree_dict", structure: "TREE" }),
    });
    const select = screen.getByLabelText("组件类型") as HTMLSelectElement;
    const values = [...select.options].map((option) => option.value);
    expect(values).toContain("select"); // NULL 通用条目恒兼容
    expect(values).toContain("tree-select"); // TREE 形态匹配条目进
  });

  test("未绑字典 enum：仅 NULL 通用条目（形态专用条目不适用——静态选项字段语义）", () => {
    renderCard({ field: { key: "t", label: "分类", dataType: "enum", widget: "select" } });
    const select = screen.getByLabelText("组件类型") as HTMLSelectElement;
    expect([...select.options].map((option) => option.value)).toEqual(["", "select"]);
  });
});
