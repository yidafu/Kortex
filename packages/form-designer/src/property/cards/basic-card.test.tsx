/**
 * basic 卡测试（basic / default / validation 卡语义锚）：键三连校验拒写 +
 * 草稿态不回弹 / 失焦还原最后合法键 + 主记录模式 true 恒写 / false 剔键。
 * （键唯一域含子表列递归——原仓 U10 major-7 语义锚。）
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { useState, type ReactNode } from "react";
import { describe, expect, test, vi } from "vitest";
import { BasicCard } from "./basic-card";
import type { PropertyCardProps } from "../property-card";
import type { FormFieldDef } from "@kortex/form-runtime";

function field(overrides: Partial<FormFieldDef>): FormFieldDef {
  return { key: "title", label: "标题", dataType: "string", widget: "input", ...overrides };
}

const FIELDS: readonly FormFieldDef[] = [
  field({ key: "amount", label: "金额", dataType: "money", widget: "amount" }),
  {
    key: "invoice",
    label: "明细",
    dataType: "subtable",
    widget: "table-editor",
    children: [field({ key: "remark", label: "备注" })],
  },
];

function renderCard(props: Partial<PropertyCardProps> & { field: FormFieldDef }): ReturnType<
  typeof render
> & {
  onChange: ReturnType<typeof vi.fn>;
} {
  const onChange = vi.fn();
  const view = render(
    <BasicCard
      field={props.field}
      context={{
        formKey: "repair",
        widgets: [],
        fields: props.context?.fields ?? FIELDS,
        blocks: props.context?.blocks,
      }}
      onChange={props.onChange ?? onChange}
    />,
  );
  return { ...view, onChange };
}

describe("BasicCard（键三连校验——U10 major-7）", () => {
  test("格式非法拒写：留草稿 + role=alert 提示", () => {
    const { onChange } = renderCard({ field: field({}) });
    fireEvent.change(screen.getByLabelText("字段标识"), { target: { value: "Bad-Key" } });
    expect(onChange).not.toHaveBeenCalled();
    expect(screen.getByRole("alert").textContent).toContain("标识需满足");
  });

  test("SQL 关键字末段拒写（PG 保留字 desc）", () => {
    const { onChange } = renderCard({ field: field({}) });
    fireEvent.change(screen.getByLabelText("字段标识"), { target: { value: "desc" } });
    expect(onChange).not.toHaveBeenCalled();
    expect(screen.getByRole("alert").textContent).toContain("SQL 关键字");
  });

  test("全树唯一校验：撞主表字段与撞子表列均拒写", () => {
    const { onChange } = renderCard({ field: field({}) });
    const keyInput = screen.getByLabelText("字段标识");
    fireEvent.change(keyInput, { target: { value: "amount" } });
    expect(onChange).not.toHaveBeenCalled();
    expect(screen.getByRole("alert").textContent).toContain("已被同表其他字段占用");
    fireEvent.change(keyInput, { target: { value: "remark" } });
    expect(onChange).not.toHaveBeenCalled();
  });

  test("合法新键即时提交", () => {
    const { onChange } = renderCard({ field: field({}) });
    fireEvent.change(screen.getByLabelText("字段标识"), { target: { value: "new_key" } });
    expect(onChange).toHaveBeenCalledWith(expect.objectContaining({ key: "new_key" }));
  });

  test("草稿态：删到非法中间值不回弹、失焦还原最后合法键（受控回路）", () => {
    function Harness(): ReactNode {
      const [current, setCurrent] = useState<FormFieldDef>(field({ key: "title" }));
      return (
        <BasicCard
          field={current}
          context={{ formKey: "repair", widgets: [], fields: [current] }}
          // 卡产键级 patch——宿主侧 {…current, …patch} 合并落树（panel applyPatch 同一语义）
          onChange={(patch) => setCurrent((prev) => ({ ...prev, ...patch }))}
        />
      );
    }
    render(<Harness />);
    const keyInput = screen.getByLabelText("字段标识") as HTMLInputElement;
    // 合法中间值即时提交（受控回路回写 → 输入框显新键）
    fireEvent.change(keyInput, { target: { value: "titl" } });
    expect(keyInput.value).toBe("titl");
    // 删到 1 字符：草稿保留不回弹 + 提示，非法值不写入
    fireEvent.change(keyInput, { target: { value: "t" } });
    expect(keyInput.value).toBe("t");
    expect(screen.getByRole("alert").textContent).toContain("标识需满足");
    // 失焦还原为最后合法键，提示清除
    fireEvent.blur(keyInput);
    expect(keyInput.value).toBe("titl");
    expect(screen.queryByRole("alert")).toBeNull();
  });

  test("名称 / 必填 / 只读 / 隐藏直写顶层键", () => {
    const onChange = vi.fn();
    renderCard({ field: field({}), onChange });
    fireEvent.change(screen.getByLabelText("字段名称"), { target: { value: "报修标题" } });
    expect(onChange).toHaveBeenLastCalledWith(expect.objectContaining({ label: "报修标题" }));
    fireEvent.click(screen.getByRole("switch", { name: "是否必填" }));
    expect(onChange).toHaveBeenLastCalledWith(expect.objectContaining({ required: true }));
    fireEvent.click(screen.getByRole("switch", { name: "是否只读" }));
    expect(onChange).toHaveBeenLastCalledWith(expect.objectContaining({ readonly: true }));
    fireEvent.click(screen.getByRole("switch", { name: "是否隐藏" }));
    expect(onChange).toHaveBeenLastCalledWith(expect.objectContaining({ hidden: true }));
  });

  test("主记录模式（仅 subtable）：true 恒写；false 剔键（fieldConfig patch undefined）", () => {
    const onChange = vi.fn();
    const { rerender } = renderCard({
      field: field({ key: "items", dataType: "subtable", widget: "table-editor", children: [] }),
      onChange,
    });
    expect(screen.getByRole("switch", { name: "主记录模式" })).toBeTruthy();
    fireEvent.click(screen.getByRole("switch", { name: "主记录模式" }));
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ fieldConfig: { primaryMode: true } }),
    );
    // 关闭（false 剔键）：patch 携 primaryMode: undefined → panel 空值键剔除收口
    rerender(
      <BasicCard
        field={field({
          key: "items",
          dataType: "subtable",
          widget: "table-editor",
          children: [],
          fieldConfig: { primaryMode: true },
        })}
        context={{ formKey: "repair", widgets: [], fields: [] }}
        onChange={onChange}
      />,
    );
    fireEvent.click(screen.getByRole("switch", { name: "主记录模式" }));
    const patch = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(patch.fieldConfig?.primaryMode).toBeUndefined();
  });

  test("归属块且列数 > 1 时展示跨列选择（按块列数收窄）", () => {
    const { onChange } = renderCard({
      field: field({ group: "main", span: 2 }),
      context: {
        formKey: "repair",
        widgets: [],
        fields: FIELDS,
        blocks: [{ blockKey: "main", title: "主区", columns: 2 }],
      },
    });
    fireEvent.change(screen.getByLabelText("跨列数"), { target: { value: "1" } });
    expect(onChange).toHaveBeenCalledWith({ span: 1 });
  });

  test("单列块 / 未归属块不展示跨列选择", () => {
    renderCard({
      field: field({ group: "narrow" }),
      context: {
        formKey: "repair",
        widgets: [],
        fields: FIELDS,
        blocks: [{ blockKey: "narrow", title: "单列", columns: 1 }],
      },
    });
    expect(screen.queryByLabelText("跨列数")).toBeNull();
  });
});
