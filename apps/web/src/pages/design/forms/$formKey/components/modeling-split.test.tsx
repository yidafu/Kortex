// ModelingSplit 三栏组件测试（P3 左栏组件面板补齐批——左栏组件面板挂载位
// 语义锚 + 模板 D：左 216 WidgetPanel / 中画布 / 右属性轨）。
// 覆盖：左栏组件面板挂载（搜索置顶 + 分类分组）/ 点击组件 = 与 AddFieldDialog 同链添加（根尾
// append + 选中）/ blocks 非空时归属块默认首位（Check13 同向）/ 折叠态完全收起 / 兜底弹框仍可用。
// ModelingSplit 为受控组件——测试经 state 持有壳（onChange 回写 schema）驱动画布呈现。
import { fireEvent, render, screen, within } from "@testing-library/react";
import { useState, type ReactNode } from "react";
import { describe, expect, test, vi } from "vitest";
import type { WidgetMeta } from "@kortex/form-runtime";
import type { FormDesignContext, FormDesignSchema } from "@kortex/form-designer";
import { ModelingSplit } from "./modeling-split";

function widget(
  overrides: Partial<WidgetMeta> & Pick<WidgetMeta, "widgetKey" | "name" | "dataTypes">,
): WidgetMeta {
  return { source: "BUILTIN", status: "ENABLED", ...overrides };
}

const WIDGETS: WidgetMeta[] = [
  widget({ widgetKey: "input", name: "单行输入", dataTypes: ["string"], category: "基础" }),
  widget({ widgetKey: "number", name: "数字输入", dataTypes: ["integer"], category: "基础" }),
];

function contextOf(schema: FormDesignSchema, widgets: WidgetMeta[] = WIDGETS): FormDesignContext {
  return {
    formKey: "device-change",
    widgets,
    fields: schema.fields,
    bindings: [],
    onBindingChange: vi.fn(),
    tables: [],
  };
}

/** 受控持有壳（onChange 回写 schema——与页面 use-form-designer 同语义） */
function Harness(props: {
  initial: FormDesignSchema;
  collapsed?: boolean;
  onChange?: (next: FormDesignSchema) => void;
  locateRequest?: { fieldKey: string; token: number } | null;
}): ReactNode {
  const [schema, setSchema] = useState<FormDesignSchema>(props.initial);
  return (
    <ModelingSplit
      schema={schema}
      context={contextOf(schema)}
      onChange={(next) => {
        setSchema(next);
        props.onChange?.(next);
      }}
      widgetPanelCollapsed={props.collapsed}
      locateRequest={props.locateRequest ?? null}
    />
  );
}

describe("ModelingSplit（设计器三栏）", () => {
  test("左栏组件面板挂载：搜索框 + 分类分组 + 组件项呈现", () => {
    render(<Harness initial={{ fields: [] }} />);
    expect(screen.getByText("组件面板")).toBeTruthy();
    expect(screen.getByLabelText("搜索组件")).toBeTruthy();
    expect(screen.getByText("基础")).toBeTruthy();
    expect(screen.getByRole("button", { name: "添加组件 单行输入" })).toBeTruthy();
  });

  test("点击组件项走添加回调链：根尾新增字段并选中（画布呈现新行）", () => {
    const onChange = vi.fn();
    render(<Harness initial={{ fields: [] }} onChange={onChange} />);
    fireEvent.click(screen.getByRole("button", { name: "添加组件 单行输入" }));
    expect(onChange).toHaveBeenCalledTimes(1);
    const next = onChange.mock.calls[0]?.[0] as FormDesignSchema;
    expect(next.fields).toHaveLength(1);
    expect(next.fields[0]?.dataType).toBe("string");
    expect(next.fields[0]?.widget).toBe("input");
    // 新行呈现于画布（FieldListCard 行 aria-label = 字段 {label}；默认名 = 类型（键）形态）
    expect(screen.getByRole("button", { name: "字段 单行文本（field_1）" })).toBeTruthy();
  });

  test("blocks 非空时组件面板新增字段默认归属首位块（Check13 同向）", () => {
    const onChange = vi.fn();
    render(
      <Harness
        initial={{
          fields: [],
          blocks: [
            { blockKey: "b_detail", title: "明细", sortNo: 2 },
            { blockKey: "b_basic", title: "基本信息", sortNo: 1 },
          ],
        }}
        onChange={onChange}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: "添加组件 单行输入" }));
    const next = onChange.mock.calls[0]?.[0] as FormDesignSchema;
    expect(next.fields[0]?.group).toBe("b_basic");
  });

  test("折叠态：组件面板完全收起（aside 宽度归零；画布与属性轨不受影响）", () => {
    const { container } = render(<Harness initial={{ fields: [] }} collapsed />);
    // Split 折叠 = 外层 aside 内联 width 0 + display:none（jsdom 不解析 StyleX 类表——按内联宽断言；
    // 文档序首个 aside = Split 左栏壳，WidgetPanel 自身的 <aside> 嵌套其内）
    const splitAside = container.querySelector("aside") as HTMLElement;
    expect(splitAside.style.width).toBe("0px");
    expect(screen.getByText("添加字段")).toBeTruthy();
  });

  test("locateRequest：按字段键选中画布行（发布 issue / 保存 42201 深链）", () => {
    const initial: FormDesignSchema = {
      fields: [
        { key: "title", label: "标题", dataType: "string", widget: "input" },
        { key: "note", label: "备注", dataType: "text", widget: "textarea" },
      ],
    };
    const { rerender } = render(<Harness initial={initial} />);
    rerender(<Harness initial={initial} locateRequest={{ fieldKey: "note", token: 1 }} />);
    expect(screen.getByRole("button", { name: "字段 备注" }).getAttribute("data-selected")).toBe(
      "",
    );
    // 未命中键不改变已有选中（无副作用）
    rerender(<Harness initial={initial} locateRequest={{ fieldKey: "missing", token: 2 }} />);
    expect(screen.getByRole("button", { name: "字段 备注" }).getAttribute("data-selected")).toBe(
      "",
    );
  });

  test("AddFieldDialog 兜底保留：画布添加入口打开弹框可建字段", () => {
    render(<Harness initial={{ fields: [] }} />);
    fireEvent.click(screen.getAllByRole("button", { name: "添加字段" })[0] as HTMLElement);
    const dialog = screen.getByRole("dialog");
    expect(dialog).toBeTruthy();
    // 弹框要素位（标识/名称）在——与组件面板直加双通道并存
    expect(within(dialog).getByLabelText("字段标识")).toBeTruthy();
    expect(within(dialog).getByLabelText("字段名称")).toBeTruthy();
  });
});
