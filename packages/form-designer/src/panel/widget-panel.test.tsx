/**
 * 组件面板测试（§2-6「WidgetPanel」行语义锚——原 widget-panel.test 3 用例语义对照迁移
 * + FD1 增量）：category 分组 + sortNo 组内排序 + 来源 tag 三来源文案 + 点击回传
 * widget 元数据 + 搜索过滤 + 空注册表提示。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { WidgetPanel } from "./widget-panel";
import type { WidgetMeta } from "@kortex/form-runtime";

function widget(
  overrides: Partial<WidgetMeta> & Pick<WidgetMeta, "widgetKey" | "name" | "dataTypes">,
): WidgetMeta {
  return { source: "BUILTIN", status: "ENABLED", ...overrides };
}

const WIDGETS: WidgetMeta[] = [
  widget({
    widgetKey: "input",
    name: "单行输入",
    dataTypes: ["string"],
    category: "基础",
    sortNo: 2,
  }),
  widget({
    widgetKey: "select",
    name: "下拉选择",
    dataTypes: ["enum"],
    category: "基础",
    sortNo: 1,
  }),
  widget({
    widgetKey: "signature-pad",
    name: "签名板",
    dataTypes: ["richtext"],
    category: "扩展组件",
    source: "PLUGIN",
    pluginId: "p1",
  }),
  widget({
    widgetKey: "amount-input",
    name: "金额输入",
    dataTypes: ["money"],
    category: "基础",
    source: "CUSTOM",
  }),
];

describe("WidgetPanel（组件面板）", () => {
  test("按 category 分组渲染，来源 tag 三来源文案", () => {
    render(<WidgetPanel widgets={WIDGETS} onAddWidget={vi.fn()} />);
    expect(screen.getByText("基础")).toBeTruthy();
    expect(screen.getByText("扩展组件")).toBeTruthy();
    expect(screen.getAllByText("内置").length).toBeGreaterThan(0);
    expect(screen.getByText("自定义")).toBeTruthy();
    expect(screen.getByText("插件")).toBeTruthy();
  });

  test("组内 sortNo 排序（select sortNo=1 先于 input sortNo=2）", () => {
    render(<WidgetPanel widgets={WIDGETS} onAddWidget={vi.fn()} />);
    const items = screen
      .getAllByRole("button", { name: /添加组件/ })
      .map((button) => button.textContent);
    expect(items.findIndex((text) => text?.includes("下拉选择"))).toBeLessThan(
      items.findIndex((text) => text?.includes("单行输入")),
    );
  });

  test("点击组件项回传 widget 元数据（onAddWidget 词表）", () => {
    const onAddWidget = vi.fn();
    render(<WidgetPanel widgets={WIDGETS} onAddWidget={onAddWidget} />);
    fireEvent.click(screen.getByRole("button", { name: "添加组件 单行输入" }));
    expect(onAddWidget).toHaveBeenCalledTimes(1);
    expect(onAddWidget.mock.calls[0]?.[0]).toMatchObject({
      widgetKey: "input",
      dataTypes: ["string"],
    });
  });

  test("搜索框：名称 / widgetKey 包含匹配过滤", () => {
    render(<WidgetPanel widgets={WIDGETS} onAddWidget={vi.fn()} />);
    fireEvent.change(screen.getByLabelText("搜索组件"), { target: { value: "签名" } });
    expect(screen.getByRole("button", { name: "添加组件 签名板" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "添加组件 单行输入" })).toBeNull();
    fireEvent.change(screen.getByLabelText("搜索组件"), { target: { value: "amount" } });
    expect(screen.getByRole("button", { name: "添加组件 金额输入" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "添加组件 签名板" })).toBeNull();
  });

  test("空注册表：提示注册表驱动语义（D20）", () => {
    render(<WidgetPanel widgets={[]} onAddWidget={vi.fn()} />);
    expect(screen.getByText("组件面板由注册表（form-meta）驱动，暂无可用组件")).toBeTruthy();
  });

  test("搜索无命中：回落空态位（不渲染分组）", () => {
    render(<WidgetPanel widgets={WIDGETS} onAddWidget={vi.fn()} />);
    fireEvent.change(screen.getByLabelText("搜索组件"), { target: { value: "zzz" } });
    expect(screen.queryByRole("button", { name: /添加组件/ })).toBeNull();
  });
});
