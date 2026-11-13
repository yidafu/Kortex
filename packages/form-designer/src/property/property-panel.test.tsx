/**
 * 属性面板编排测试（§2-6 测试要点矩阵「property 编排」行语义锚——原 property-panel.test
 * 18 用例语义对照迁移，不逐文件搬运）：
 * 空值键剔除统一收口 / 写通道二分（widgetConfig 整替换 + stableText 防抖）/ 挂载条件矩阵
 * （dict 段仅 enum/enum_multi、options 绑字典退场、storage 非 subtable、agg 仅子表、
 * compute 非 subtable、configSchema 有 schema 才挂）/ dictKey Select 供给与清空。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { useState, type ReactNode } from "react";
import { describe, expect, test, vi } from "vitest";
import { PropertyPanel, stableText } from "./property-panel";
import type { FormDesignContext } from "./property-card";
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

describe("PropertyPanel（挂载条件矩阵——§2-10-4⑨）", () => {
  /** 卡组标题查询（CardShell 标题为 div；行标签为 span——selector 区分同名文本） */
  const sectionTitle = (text: string): HTMLElement | null =>
    screen.queryByText(text, { selector: "div" });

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

describe("PropertyPanel（空值键剔除统一收口——表单域 §3.6）", () => {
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
});
