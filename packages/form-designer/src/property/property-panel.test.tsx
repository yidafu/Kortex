/**
 * 属性面板编排测试（测试要点矩阵「property 编排」行语义锚——原 property-panel.test
 * 18 用例语义对照迁移，不逐文件搬运）：
 * 空值键剔除统一收口 / 写通道二分（widgetConfig 整替换 + stableText 防抖）/ 挂载条件矩阵
 * （dict 段仅 enum/enum_multi、options 绑字典退场、storage 非 subtable、agg 仅子表、
 * compute 非 subtable、configSchema 有 schema 才挂）/ dictKey Select 供给与清空。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { useState, type ReactNode } from "react";
import { beforeEach, describe, expect, test, vi } from "vitest";
import { CardShell, type FormDesignContext } from "./property-card";
import { PropertyPanel, stableText } from "./property-panel";
import { PROPERTY_SECTIONS_STORAGE_KEY } from "./sections";
import type { FormFieldDef, WidgetMeta } from "@kortex/form-runtime";

function widget(
  overrides: Partial<WidgetMeta> & Pick<WidgetMeta, "widgetKey" | "name" | "dataTypes">,
): WidgetMeta {
  return { source: "BUILTIN", status: "ENABLED", ...overrides };
}

const WIDGETS: WidgetMeta[] = [
  widget({ widgetKey: "input", name: "单行输入", dataTypes: ["string", "integer"] }),
  widget({ widgetKey: "amount", name: "金额输入", dataTypes: ["money", "decimal"] }),
  widget({
    widgetKey: "configurable",
    name: "可配组件",
    dataTypes: ["string"],
    configSchema: {
      type: "object",
      properties: { prefix: { type: "string", title: "前缀" } },
    },
  }),
];

function field(overrides: Partial<FormFieldDef>): FormFieldDef {
  return { key: "title", label: "标题", dataType: "string", widget: "input", ...overrides };
}

export function baseCtx(overrides?: Partial<FormDesignContext>): FormDesignContext {
  return { formKey: "repair", widgets: WIDGETS, fields: [field({})], ...overrides };
}

/** 受控回路 harness：onChange 回写 field（原仓 property-panel.test 同款口径） */
function ControlledPanel(props: {
  initial: FormFieldDef;
  ctx?: FormDesignContext;
  onChange?: (next: FormFieldDef) => void;
}): ReactNode {
  const [current, setCurrent] = useState(props.initial);
  return (
    <PropertyPanel
      field={current}
      context={props.ctx ?? baseCtx({ fields: [current] })}
      onChange={(next) => {
        props.onChange?.(next);
        setCurrent(next);
      }}
    />
  );
}

/** 分节折叠头（模块级——跨 describe 共用；折叠态标题/摘要同在 button 内） */
function sectionHead(title: string): HTMLButtonElement | null {
  return screen.queryByText(title, { selector: "button span" })?.closest("button") ?? null;
}

/** 全部展开（折叠默认集下与卡体交互前置——校验/联动/计算等默认收起） */
function expandAll(): void {
  const button = screen.queryByRole("button", { name: "全部展开" });
  if (button !== null) fireEvent.click(button);
}

describe("PropertyPanel（挂载条件矩阵）", () => {
  /**
   * 卡组标题查询（分节折叠后标题 span 位于 sectionHead button 内——selector 匹配
   * 「button 内 span」；CardRow 行标签 span 不在 button 内，同名文本照旧区分）。
   */
  const sectionTitle = (text: string): HTMLElement | null =>
    screen.queryByText(text, { selector: "div,button span" });

  beforeEach(() => {
    localStorage.clear(); // 折叠记忆跨用例隔离（T1.3 持久化通道）
  });

  test("未选中字段：空态提示", () => {
    render(<PropertyPanel field={undefined} context={baseCtx()} onChange={vi.fn()} />);
    expect(screen.getByText("请在左侧选择字段查看与编辑属性")).toBeTruthy();
  });

  test("string 字段：恒挂卡全出（basic/widget/default/storage/validation/linkage/compute/semantic）", () => {
    render(<PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />);
    expect(sectionTitle("基本信息")).toBeTruthy();
    expect(sectionTitle("组件")).toBeTruthy();
    expect(sectionTitle("默认值")).toBeTruthy();
    expect(sectionTitle("数据绑定")).toBeTruthy();
    expect(sectionTitle("校验规则")).toBeTruthy();
    expect(sectionTitle("联动")).toBeTruthy();
    expect(sectionTitle("计算")).toBeTruthy();
    expect(sectionTitle("业务语义")).toBeTruthy();
  });

  test("subtable 字段：default/storage/compute 退场、agg 出场（仅子表）", () => {
    render(
      <PropertyPanel
        field={field({ key: "items", dataType: "subtable", widget: "table-editor", children: [] })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(sectionTitle("汇总")).toBeTruthy();
    expect(sectionTitle("默认值")).toBeNull();
    expect(sectionTitle("数据绑定")).toBeNull();
    expect(sectionTitle("计算")).toBeNull();
  });

  test("dict 段仅 enum/enum_multi：string 不出字典组、enum 出示", () => {
    const { rerender } = render(
      <PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />,
    );
    expect(sectionTitle("字典")).toBeNull();
    rerender(
      <PropertyPanel
        field={field({ dataType: "enum", widget: "select" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(sectionTitle("字典")).toBeTruthy();
  });

  test("options 卡：enum 未绑字典出示，绑字典后退场", () => {
    const { rerender } = render(
      <PropertyPanel
        field={field({ dataType: "enum", widget: "select" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(sectionTitle("静态选项")).toBeTruthy();
    rerender(
      <PropertyPanel
        field={field({ dataType: "enum", widget: "select", dictKey: "fault_category" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(sectionTitle("静态选项")).toBeNull();
  });

  test("configSchema 动态段：widget 声明 schema 才挂载（E13）", () => {
    render(
      <PropertyPanel
        field={field({ widget: "configurable" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(sectionTitle("组件配置")).toBeTruthy();
  });
});

describe("PropertyPanel（空值键剔除统一收口）", () => {
  test("数字输入写 fieldConfig 键；清空剔键；归空移除整键", () => {
    const onChange = vi.fn();
    const { rerender } = render(
      <PropertyPanel field={field({})} context={baseCtx()} onChange={onChange} />,
    );
    fireEvent.change(screen.getByLabelText("最大长度"), { target: { value: "64" } });
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ fieldConfig: { maxLength: 64 } }),
    );
    rerender(
      <PropertyPanel
        field={field({ fieldConfig: { maxLength: 64 } })}
        context={baseCtx()}
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByLabelText("最大长度"), { target: { value: "" } });
    const last = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(last.fieldConfig).toBeUndefined();
    expect("fieldConfig" in last).toBe(false);
  });

  test("既有 fieldConfig 键保留合并：pattern 写入不清掉 minLength", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({ fieldConfig: { minLength: 2 } })}
        context={baseCtx()}
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByLabelText("正则表达式"), { target: { value: "^\\d{4}$" } });
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ fieldConfig: { minLength: 2, pattern: "^\\d{4}$" } }),
    );
  });

  test("money 字段渲染数值区间不渲染长度（DataTypeBehavior.family 判据）", () => {
    render(
      <PropertyPanel
        field={field({ dataType: "money", widget: "amount" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(screen.getByLabelText("最小值")).toBeTruthy();
    expect(screen.queryByLabelText("最大长度")).toBeNull();
    expect(screen.getByLabelText("小数位数")).toBeTruthy();
  });

  test("默认值卡：数值转 number、清空剔键", () => {
    const onChange = vi.fn();
    const { rerender } = render(
      <PropertyPanel
        field={field({ dataType: "integer", widget: "input" })}
        context={baseCtx()}
        onChange={onChange}
      />,
    );
    expandAll(); // 默认值卡默认收起——先展开再交互
    fireEvent.change(screen.getByLabelText("默认值"), { target: { value: "5" } });
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ fieldConfig: { defaultValue: 5 } }),
    );
    rerender(
      <PropertyPanel
        field={field({ dataType: "integer", widget: "input", fieldConfig: { defaultValue: 5 } })}
        context={baseCtx()}
        onChange={onChange}
      />,
    );
    fireEvent.change(screen.getByLabelText("默认值"), { target: { value: "" } });
    const last = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(last.fieldConfig).toBeUndefined();
  });

  test("静态选项行增删：添加行回传数组；受控回路删除到空集剔键", () => {
    const onChange = vi.fn();
    render(
      <ControlledPanel
        initial={field({ dataType: "enum", widget: "select" })}
        ctx={baseCtx()}
        onChange={onChange}
      />,
    );
    expandAll(); // 静态选项卡默认收起
    fireEvent.click(screen.getByRole("button", { name: "添加选项" }));
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ fieldConfig: { options: [{ label: "", value: "" }] } }),
    );
    // 受控回路：onChange 已回写 → 行真实渲染 → 删除到空集
    fireEvent.click(screen.getAllByRole("button", { name: "删除" }).at(-1)!);
    const last = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(last.fieldConfig).toBeUndefined();
  });

  test("脚本三键写入：validateScript 无 dataType 门槛、defaultValueScript 清空剔键", () => {
    const onChange = vi.fn();
    render(
      <ControlledPanel
        initial={field({ key: "due", label: "截止", dataType: "datetime", widget: "input" })}
        ctx={baseCtx()}
        onChange={onChange}
      />,
    );
    expandAll(); // 校验 / 默认值卡默认收起
    fireEvent.change(screen.getByLabelText("自定义校验脚本"), {
      target: { value: "function evaluate(ctx){ return ctx.due != null; }" },
    });
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        fieldConfig: { validateScript: "function evaluate(ctx){ return ctx.due != null; }" },
      }),
    );
    fireEvent.change(screen.getByLabelText("默认值脚本"), {
      target: { value: "" },
    });
    // 脚本清空 → defaultValueScript 剔键；validateScript 保留（受控回路合并态）
    const last = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(last.fieldConfig?.validateScript).toBeDefined();
    expect(last.fieldConfig?.defaultValueScript).toBeUndefined();
  });
});

describe("PropertyPanel（compute / semantic——同一写入位互斥）", () => {
  const SIBLINGS = [
    field({ key: "amount", label: "金额", dataType: "money", widget: "amount" }),
    field({
      key: "invoice",
      label: "明细",
      dataType: "subtable",
      widget: "table-editor",
      children: [field({ key: "remark", label: "备注" })],
    }),
  ];

  test("计算开关写 semanticRole=computed（onComputedChange 统一落位语义）", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({ key: "tax", label: "税额", dataType: "money", widget: "amount" })}
        context={baseCtx({ fields: SIBLINGS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 计算卡默认收起
    fireEvent.click(screen.getByRole("switch", { name: "计算字段" }));
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ semanticRole: "computed" }),
    );
  });

  test("变量 chip 以 ctx.<key> 追加进脚本（非 ${} 形态）", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({
          key: "tax",
          label: "税额",
          dataType: "money",
          widget: "amount",
          semanticRole: "computed",
          fieldConfig: { computeScript: "function evaluate(ctx){ return " },
        })}
        context={baseCtx({ fields: SIBLINGS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 计算卡默认收起
    fireEvent.click(screen.getByRole("button", { name: "插入 ctx.amount" }));
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({
        fieldConfig: { computeScript: "function evaluate(ctx){ return ctx.amount" },
      }),
    );
  });

  test("deadline 开关写 semanticRole=deadline（仅 datetime 出示；sensitiveLevel 选择落值）", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({ key: "due", label: "截止", dataType: "datetime", widget: "input" })}
        context={baseCtx()}
        onChange={onChange}
      />,
    );
    expandAll(); // 业务语义卡默认收起
    fireEvent.click(screen.getByRole("switch", { name: "截止时间标记" }));
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ semanticRole: "deadline" }),
    );
    fireEvent.change(screen.getByLabelText("敏感级"), { target: { value: "LOW" } });
    expect(onChange).toHaveBeenLastCalledWith(expect.objectContaining({ sensitiveLevel: "LOW" }));
  });

  test("非 datetime 字段不出示 deadline 开关（仅提示位）", () => {
    render(
      <PropertyPanel
        field={field({ dataType: "date", widget: "input" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    expect(screen.queryByRole("switch", { name: "截止时间标记" })).toBeNull();
    expect(screen.getByText(/截止时间标记仅日期时间/)).toBeTruthy();
  });
});

describe("PropertyPanel（dictKey 下拉——可空引用 + valueLabel 容错）", () => {
  const DICT_OPTIONS = [
    { value: "fault_category", label: "故障分类（fault_category）" },
    { value: "device_kind", label: "设备类型（device_kind）" },
  ];

  test("目录供给：选项含「未设置」与目录项；选中写 dictKey", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({ dataType: "enum", widget: "select" })}
        context={baseCtx({ dictKeyOptions: DICT_OPTIONS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 字典卡默认收起
    const select = screen.getByLabelText("字典键") as HTMLSelectElement;
    const labels = [...select.options].map((option) => option.textContent);
    expect(labels).toContain("未设置");
    expect(labels).toContain("故障分类（fault_category）");
    fireEvent.change(select, { target: { value: "fault_category" } });
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ dictKey: "fault_category" }),
    );
  });

  test("选「未设置」清空 dictKey（undefined 承载——可空引用）", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({ dataType: "enum", widget: "select", dictKey: "fault_category" })}
        context={baseCtx({ dictKeyOptions: DICT_OPTIONS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 字典卡默认收起
    fireEvent.change(screen.getByLabelText("字典键"), { target: { value: "" } });
    const last = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(last.dictKey).toBeUndefined();
  });

  test("目录外已存键原码回显（valueLabel 容错——补注入选项）", () => {
    render(
      <PropertyPanel
        field={field({ dataType: "enum", widget: "select", dictKey: "legacy_key" })}
        context={baseCtx({ dictKeyOptions: DICT_OPTIONS })}
        onChange={vi.fn()}
      />,
    );
    expandAll(); // 字典卡默认收起
    const select = screen.getByLabelText("字典键") as HTMLSelectElement;
    expect(select.value).toBe("legacy_key");
    expect([...select.options].some((option) => option.value === "legacy_key")).toBe(true);
  });
});

describe("PropertyPanel（联动卡——parse/只读保留分支）", () => {
  const SIBLINGS = [
    field({ key: "amount", label: "金额", dataType: "money", widget: "amount" }),
    field({
      key: "invoice",
      label: "明细",
      dataType: "subtable",
      widget: "table-editor",
      children: [field({ key: "remark", label: "备注" })],
    }),
  ];

  test("添加规则：target 恒本字段键、效果缺省 HIDE、首候选 EQ", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({ key: "result", label: "结论" })}
        context={baseCtx({ fields: SIBLINGS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 联动卡默认收起
    fireEvent.click(screen.getByRole("button", { name: "添加联动规则" }));
    const patch = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    const rules = patch.fieldConfig?.linkage as Record<string, unknown>[];
    expect(rules).toHaveLength(1);
    expect(rules[0]?.target).toBe("result");
    expect(rules[0]?.effect).toBe("HIDE");
    const condition = rules[0]?.condition as Record<string, unknown>;
    expect(condition.kind).toBe("group");
    expect((condition.conditions as unknown[])[0]).toMatchObject({
      field: "amount",
      op: "EQ",
    });
  });

  test("点分路径存量规则复活可编辑；行集量词缺省 some 显式落线", () => {
    const onChange = vi.fn();
    render(
      <ControlledPanel
        initial={field({
          key: "result",
          label: "结论",
          fieldConfig: {
            linkage: [
              {
                target: "result",
                effect: "HIDE",
                condition: {
                  kind: "group",
                  conjunction: "AND",
                  conditions: [{ kind: "condition", field: "invoice.remark", op: "EMPTY" }],
                },
              },
            ],
          },
        })}
        ctx={baseCtx({ fields: SIBLINGS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 联动卡默认收起
    expect(screen.getByLabelText("联动效果 1")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "添加条件行" }));
    const patch = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    const rules = patch.fieldConfig?.linkage as Record<string, unknown>[];
    const condition = rules[0]?.condition as Record<string, unknown> | undefined;
    const conditions = (condition?.conditions ?? []) as Record<string, unknown>[];
    expect(conditions[0]).toMatchObject({
      field: "invoice.remark",
      op: "EMPTY",
      quantifier: "some",
    });
  });

  test("外指规则只读展示且移除写回空（不误改）", () => {
    const onChange = vi.fn();
    render(
      <PropertyPanel
        field={field({
          key: "result",
          label: "结论",
          fieldConfig: {
            linkage: [
              {
                target: "other_field",
                effect: "SHOW",
                condition: {
                  kind: "group",
                  conjunction: "OR",
                  conditions: [{ kind: "condition", field: "amount", op: "GT", value: "100" }],
                },
              },
            ],
          },
        })}
        context={baseCtx({ fields: SIBLINGS })}
        onChange={onChange}
      />,
    );
    expandAll(); // 联动卡默认收起
    expect(screen.getByText(/外指规则/)).toBeTruthy();
    expect(screen.queryByLabelText("联动效果 1")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "移除该规则" }));
    const last = onChange.mock.calls.at(-1)?.[0] as FormFieldDef;
    expect(last.fieldConfig).toBeUndefined();
  });
});

describe("PropertyPanel（configSchema 动态段——写通道二分第二通道）", () => {
  test("DynamicForm 值变更 → widgetConfig 整对象替换回写", () => {
    const onChange = vi.fn();
    render(
      <ControlledPanel
        initial={field({ widget: "configurable" })}
        ctx={baseCtx()}
        onChange={onChange}
      />,
    );
    expandAll(); // 组件配置卡默认收起
    const input = screen.getByLabelText("前缀");
    fireEvent.change(input, { target: { value: "REP" } });
    expect(onChange).toHaveBeenLastCalledWith(
      expect.objectContaining({ widgetConfig: expect.objectContaining({ prefix: "REP" }) }),
    );
  });

  test("无变更不回写：受控回路同值再渲染不产生新 onChange（stableText 指纹）", () => {
    const onChange = vi.fn();
    render(
      <ControlledPanel
        initial={field({ widget: "configurable" })}
        ctx={baseCtx()}
        onChange={onChange}
      />,
    );
    expandAll(); // 组件配置卡默认收起
    const input = screen.getByLabelText("前缀");
    fireEvent.change(input, { target: { value: "REP" } });
    const calls = onChange.mock.calls.length;
    // 受控回路回写后 DynamicForm 重渲染携同值——指纹相同不回写
    fireEvent.change(input, { target: { value: "REP" } });
    expect(onChange.mock.calls.length).toBe(calls);
  });

  test("stableText：键序无关指纹（纯计算锚）", () => {
    expect(stableText({ a: 1, b: 2 })).toBe(stableText({ b: 2, a: 1 }));
    expect(stableText({ a: 1 })).not.toBe(stableText({ a: 2 }));
  });

  test("stableText：嵌套对象与数组内容参与指纹（嵌套配置不被静默丢弃）", () => {
    // 顶层键相同的嵌套对象必须区分（旧实现用顶层键数组做 replacer，嵌套键会被清空）
    expect(stableText({ opts: { x: 1 } })).not.toBe(stableText({ opts: { x: 2 } }));
    expect(stableText({ opts: { x: 1 } })).toContain('"x":1');
    // 嵌套键序无关
    expect(stableText({ opts: { x: 1, y: 2 } })).toBe(stableText({ opts: { y: 2, x: 1 } }));
    // 数组内对象同样参与指纹
    expect(stableText({ list: [{ a: 1 }] })).not.toBe(stableText({ list: [{ a: 2 }] }));
  });
});

describe("PropertyPanel（分节折叠——面板三段落码批）", () => {
  beforeEach(() => {
    localStorage.clear();
  });

  test("默认展开集：基础/组件/数据绑定展开；校验/联动折叠（内容在 DOM 但不可见）", () => {
    render(<PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />);
    expect(sectionHead("基本信息")?.getAttribute("aria-expanded")).toBe("true");
    expect(sectionHead("组件")?.getAttribute("aria-expanded")).toBe("true");
    expect(sectionHead("数据绑定")?.getAttribute("aria-expanded")).toBe("true");
    expect(sectionHead("校验规则")?.getAttribute("aria-expanded")).toBe("false");
    expect(sectionHead("联动")?.getAttribute("aria-expanded")).toBe("false");
    // 折叠 = hidden，不卸载——卡内容仍在 DOM（挂载矩阵不变，只改展开态；hidden 在卡体容器上）
    const script = screen.getByLabelText("自定义校验脚本") as HTMLTextAreaElement;
    expect(script.closest("[hidden]")?.hasAttribute("hidden")).toBe(true);
  });

  test("折叠头摘要自证：校验 2 条 / dictKey / 数据绑定表.列（折叠态才渲染摘要——设计如此）", () => {
    const ctx = baseCtx({
      bindings: [{ fieldKey: "title", tableName: "k2_t", columnName: "title_col" }],
      onBindingChange: vi.fn(),
      columnsOf: (table) =>
        table === "k2_t"
          ? [{ columnName: "title_col", pgType: "varchar(128)", nullable: true }]
          : [],
    });
    render(
      <PropertyPanel
        field={field({
          dataType: "enum",
          widget: "select",
          dictKey: "fault_category",
          fieldConfig: { minLength: 2, pattern: "^\\d" },
        })}
        context={ctx}
        onChange={vi.fn()}
      />,
    );
    expect(sectionHead("校验规则")?.textContent).toContain("2 条");
    expect(sectionHead("字典")?.textContent).toContain("fault_category");
    // 数据绑定默认展开 → 摘要按设计不渲染；折叠后头行自证
    fireEvent.click(sectionHead("数据绑定")!);
    expect(sectionHead("数据绑定")?.textContent).toContain("k2_t.title_col · varchar(128)");
  });

  test("未绑定摘要文案（summaryTone=danger 承载——语义断言不看像素；折叠态自证）", () => {
    render(
      <PropertyPanel
        field={field({})}
        context={baseCtx({ bindings: [], onBindingChange: vi.fn() })}
        onChange={vi.fn()}
      />,
    );
    fireEvent.click(sectionHead("数据绑定")!);
    expect(sectionHead("数据绑定")?.textContent).toContain("未绑定");
  });

  test("全部展开/收起：对全部分节键落值且按钮名随态切换", () => {
    render(<PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />);
    expect(screen.queryByRole("button", { name: "全部展开" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "全部展开" }));
    expect(sectionHead("校验规则")?.getAttribute("aria-expanded")).toBe("true");
    expect(sectionHead("联动")?.getAttribute("aria-expanded")).toBe("true");
    expect(screen.queryByRole("button", { name: "全部收起" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "全部收起" }));
    expect(sectionHead("基本信息")?.getAttribute("aria-expanded")).toBe("false");
    expect(sectionHead("组件")?.getAttribute("aria-expanded")).toBe("false");
  });

  test("单节 toggle 折叠 + 记忆：重挂后保持（localStorage 通道）", () => {
    const { unmount } = render(
      <PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />,
    );
    fireEvent.click(sectionHead("校验规则")!); // 折叠 → 展开
    expect(sectionHead("校验规则")?.getAttribute("aria-expanded")).toBe("true");
    unmount();
    render(<PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />);
    expect(sectionHead("校验规则")?.getAttribute("aria-expanded")).toBe("true"); // 记忆保持
    expect(sectionHead("联动")?.getAttribute("aria-expanded")).toBe("false"); // 未触达键保默认
  });

  test("损坏持久档回默认展开集", () => {
    localStorage.setItem(PROPERTY_SECTIONS_STORAGE_KEY, "{bad json");
    render(<PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />);
    expect(sectionHead("基本信息")?.getAttribute("aria-expanded")).toBe("true");
    expect(sectionHead("校验规则")?.getAttribute("aria-expanded")).toBe("false");
  });

  test("换字段复位：卡区容器 key={field.key} 重挂（滚回顶部语义位）", () => {
    const { rerender } = render(
      <PropertyPanel field={field({})} context={baseCtx()} onChange={vi.fn()} />,
    );
    // 生产 = property-panel.tsx:147 `<div key={field.key} data-kx-property-scroll …>`。
    // 原两处断言 `querySelector("[data-kx-property-scroll]")?.hasAttribute("data-kx-property-scroll")`
    // 与 `…toBeTruthy()` 由选择器自身保证为真（命中即具备该属性）＝恒真，key 语义零断言；
    // 改为节点身份断言：React 仅在 key 相同处复用 DOM 节点，key 变更必须换节点。
    const before = document.querySelector("[data-kx-property-scroll]");
    expect(before).not.toBeNull();
    rerender(
      <PropertyPanel
        field={field({ key: "device_code", label: "设备编号" })}
        context={baseCtx()}
        onChange={vi.fn()}
      />,
    );
    // key 变更 → 滚动容器整节点重挂（同节点复用 = 滚动位置残留 = 本用例要拦的缺陷）
    expect(document.querySelector("[data-kx-property-scroll]")).not.toBe(before);
    expect(screen.getByText("设备编号")).toBeTruthy();
  });

  test("CardShell 无 sectionKey 退化静态标题（旧用法 / 独立卡渲染不破）", () => {
    render(<CardShell title="静态标题">内容体</CardShell>);
    expect(screen.queryByRole("button")).toBeNull();
    expect(screen.getByText("静态标题", { selector: "div" })).toBeTruthy();
    expect(screen.getByText("内容体")).toBeTruthy();
  });
});
