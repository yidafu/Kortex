/**
 * 汇总卡测试（§2-3 agg 行 + 原 property-agg-card.test 语义对照迁移）：非子表字段不渲染
 * （卡内守卫）/ 添加规则缺省（SUM × 首列 × 首主表字段）/ 孙表列点分路径入源候选 /
 * 删除回传空集剔键（undefined → panel 收口）。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { AggCard } from "./agg-card";
import type { PropertyCardProps } from "../property-card";
import type { FormFieldDef } from "@kortex/form-runtime";

function subtableField(): FormFieldDef {
  return {
    key: "items",
    label: "明细",
    dataType: "subtable",
    widget: "table-editor",
    children: [
      { key: "qty", label: "数量", dataType: "integer", widget: "number" },
      {
        key: "parts",
        label: "工时",
        dataType: "subtable",
        widget: "table-editor",
        children: [{ key: "hours", label: "小时", dataType: "decimal", widget: "number" }],
      },
    ],
  };
}

const MAIN_FIELDS: FormFieldDef[] = [
  { key: "total_qty", label: "合计数量", dataType: "integer", widget: "number" },
  subtableField(),
];

function renderAgg(props: Partial<PropertyCardProps>): { onChange: ReturnType<typeof vi.fn> } {
  const onChange = vi.fn();
  render(
    <AggCard
      field={props.field ?? subtableField()}
      context={props.context ?? { formKey: "repair", widgets: [], fields: MAIN_FIELDS }}
      onChange={onChange}
    />,
  );
  return { onChange };
}

describe("AggCard（汇总配置——M07 §4.10）", () => {
  test("非子表字段不渲染（dataType 守卫；挂载矩阵双保险）", () => {
    const { container } = render(
      <AggCard
        field={MAIN_FIELDS[0]!}
        context={{ formKey: "repair", widgets: [], fields: MAIN_FIELDS }}
        onChange={vi.fn()}
      />,
    );
    expect(container).toBeEmptyDOMElement();
  });

  test("添加规则缺省：SUM × 首列 qty × 首主表字段 total_qty", () => {
    const { onChange } = renderAgg({});
    fireEvent.click(screen.getByRole("button", { name: "添加汇总规则" }));
    expect(onChange).toHaveBeenCalledWith({
      fieldConfig: { aggRules: [{ fn: "SUM", source: "qty", target: "total_qty" }] },
    });
  });

  test("源列候选含孙表列点分路径（parts.hours）", () => {
    const harness = renderAggHarness();
    fireEvent.click(screen.getByRole("button", { name: "添加汇总规则" }));
    harness.rerender();
    const source = screen.getByLabelText("来源列") as HTMLSelectElement;
    expect([...source.options].some((option) => option.value === "parts.hours")).toBe(true);
    expect([...source.options].some((option) => option.value === "qty")).toBe(true);
  });

  test("删除到空集剔键（undefined 进 patch → panel 空值键剔除收口；受控回路）", () => {
    const harness = renderAggHarness();
    fireEvent.click(screen.getByRole("button", { name: "添加汇总规则" }));
    expect(harness.onChange.mock.calls.length).toBeGreaterThan(0);
    // 受控回写后再删除
    harness.rerender();
    fireEvent.click(screen.getAllByRole("button", { name: "删除" }).at(-1)!);
    const finalPatch = harness.onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(finalPatch.fieldConfig?.aggRules).toBeUndefined();
  });
});

/** 受控回路 harness（卡产 patch → 宿主合并回写 current——panel applyPatch 同一语义；
 * rerender 以合并后 current 重挂） */
function renderAggHarness(): {
  onChange: ReturnType<typeof vi.fn>;
  rerender: () => void;
} {
  const onChange = vi.fn();
  let current: FormFieldDef = subtableField();
  const handleChange = (patch: Partial<FormFieldDef>): void => {
    onChange(patch);
    current = { ...current, ...patch };
  };
  const view = render(
    <AggCard
      field={current}
      context={{ formKey: "repair", widgets: [], fields: MAIN_FIELDS }}
      onChange={handleChange}
    />,
  );
  return {
    onChange,
    rerender: () => {
      view.rerender(
        <AggCard
          field={current}
          context={{ formKey: "repair", widgets: [], fields: MAIN_FIELDS }}
          onChange={handleChange}
        />,
      );
    },
  };
}
