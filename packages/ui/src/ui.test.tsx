// 组件基线冒烟（视觉基线的行为面——语义/角色断言，不断类名；C5 实证口径）。
import { act, fireEvent, render, screen, within } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Button } from "./button";
import { Dialog } from "./dialog";
import { Empty } from "./empty";
import { Input, Textarea } from "./input";
import { Panel } from "./panel";
import { Segmented } from "./segmented";
import { Select } from "./select";
import { Stepbar, StepbarMini, type StepbarStep } from "./stepbar";
import { Tag, KeyCap } from "./tag";
import { Tabs } from "./tabs";
import { clearToasts, toast, ToastHost } from "./toast";
import { Switch } from "./switch";

describe("控件基线", () => {
  it("Button——点击回传与禁用拦截", () => {
    const onClick = vi.fn();
    render(
      <>
        <Button onClick={onClick}>保存</Button>
        <Button disabled onClick={onClick}>
          禁用
        </Button>
      </>,
    );
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    fireEvent.click(screen.getByRole("button", { name: "禁用" }));
    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it("Select——选项回传与占位项", () => {
    const onChange = vi.fn();
    render(
      <Select
        value=""
        onChange={onChange}
        placeholder="未设置"
        options={[
          { value: "a", label: "甲" },
          { value: "b", label: "乙" },
        ]}
        ariaLabel="选择"
      />,
    );
    const select = screen.getByLabelText("选择") as HTMLSelectElement;
    expect(select.options).toHaveLength(3);
    fireEvent.change(select, { target: { value: "b" } });
    expect(onChange).toHaveBeenCalledWith("b");
  });

  it("Input/Textarea——受控回传", () => {
    const onInput = vi.fn();
    const onArea = vi.fn();
    render(
      <>
        <Input value="" onChange={onInput} ariaLabel="键名" mono />
        <Textarea value="" onChange={onArea} rows={4} ariaLabel="脚本" mono />
      </>,
    );
    fireEvent.change(screen.getByLabelText("键名"), { target: { value: "field_1" } });
    fireEvent.change(screen.getByLabelText("脚本"), {
      target: { value: "function evaluate(ctx){}" },
    });
    expect(onInput).toHaveBeenCalledWith("field_1");
    expect(onArea).toHaveBeenCalledWith("function evaluate(ctx){}");
  });

  it("Input——按键回调透传（表格内联 Enter 续行）", () => {
    const onKeyDown = vi.fn();
    render(<Input value="" onChange={() => undefined} ariaLabel="注释" onKeyDown={onKeyDown} />);
    fireEvent.keyDown(screen.getByLabelText("注释"), { key: "Enter" });
    expect(onKeyDown).toHaveBeenCalledTimes(1);
    expect(onKeyDown.mock.calls[0]?.[0]?.key).toBe("Enter");
  });

  it("Switch——切换回传", () => {
    const onChange = vi.fn();
    render(<Switch checked={false} onChange={onChange} ariaLabel="必填" />);
    fireEvent.click(screen.getByRole("switch", { name: "必填" }));
    expect(onChange).toHaveBeenCalledWith(true);
  });

  it("Segmented——互斥组回传", () => {
    const onChange = vi.fn();
    render(
      <Segmented
        value="AND"
        onChange={onChange}
        options={[
          { value: "AND", label: "且" },
          { value: "OR", label: "或" },
        ]}
        ariaLabel="组合"
      />,
    );
    fireEvent.click(screen.getByRole("radio", { name: "或" }));
    expect(onChange).toHaveBeenCalledWith("OR");
  });
});

describe("展示基线", () => {
  it("Tag——语义 tone 与状态点 / KeyCap 渲染", () => {
    render(
      <>
        <Tag tone="success" dot>
          已发布
        </Tag>
        <Tag tone="draft">草稿</Tag>
        <KeyCap tone="violet">dict_key</KeyCap>
      </>,
    );
    expect(screen.getByText("已发布")).toBeTruthy();
    expect(screen.getByText("草稿")).toBeTruthy();
    expect(screen.getByText("dict_key")).toBeTruthy();
    // dot 槽（tag.tsx:89 `{dot && <span …/>}`，dot 默认 false——:85）：带 dot 的标签
    // 首个子元素 = 状态点 span，未带 dot 的标签无子 span。getByText 命中的是标签本体
    // （直接文本子节点在其上），故按结构断言而不点类名（本文件口径）。
    // 登记缺口：dot 的同色 inline backgroundColor 不钉值——生产值为 var(--kx-success)
    // （tag.tsx:69-76 取 dotColor 表），jsdom 的 CSSStyleDeclaration 是否原样回写 var()
    // 值无法本机跑测试确证，按「断不准即不加」只钉该 span 确实渲染。
    expect(screen.getByText("已发布").querySelector("span")).not.toBeNull();
    expect(screen.getByText("草稿").querySelector("span")).toBeNull();
  });

  it("Panel——标题与操作位", () => {
    render(
      <Panel title="字段" hint="点击行编辑属性" actions={<span>3 项</span>}>
        <div>体</div>
      </Panel>,
    );
    expect(screen.getByText("字段")).toBeTruthy();
    expect(screen.getByText("点击行编辑属性")).toBeTruthy();
    // actions 槽（panel.tsx:81）落在卡头 <header>（:76）内，不落卡体（:84）——
    // 断槽文案存在且与标题同处 header，钉「操作位归位」而非仅「渲染了」。
    const header = screen.getByText("字段").closest("header");
    expect(header).not.toBeNull();
    expect(header?.textContent).toContain("3 项");
  });

  it("Tabs——活动态与徽标", () => {
    const onChange = vi.fn();
    render(
      <Tabs
        activeKey="canvas"
        onChange={onChange}
        tabs={[
          { key: "canvas", label: "表单画布" },
          { key: "overview", label: "绑定总览", badge: 2 },
        ]}
      />,
    );
    const overview = screen.getByRole("tab", { name: /绑定总览/ });
    fireEvent.click(overview);
    expect(onChange).toHaveBeenCalledWith("overview");
    expect(screen.getByRole("tab", { name: /表单画布/ }).getAttribute("aria-selected")).toBe(
      "true",
    );
    // 徽标槽（tabs.tsx:93-95）：badge !== undefined && badge > 0 才渲染计数 span
    expect(within(overview).getByText("2")).toBeTruthy();
    // 无 badge 的页签不出计数位（tabs 标签本体的直接文本 = label）
    expect(within(screen.getByRole("tab", { name: /表单画布/ })).queryByText("2")).toBeNull();
  });

  it("Empty——文案与操作", () => {
    render(<Empty text="暂无字段" action={<button type="button">添加字段</button>} />);
    expect(screen.getByText("暂无字段")).toBeTruthy();
    expect(screen.getByRole("button", { name: "添加字段" })).toBeTruthy();
  });
});

const steps: StepbarStep[] = [
  { key: "type", label: "类型配置", state: "done" },
  { key: "table", label: "表结构建模", state: "done", warn: true },
  { key: "form", label: "表单设计", state: "current" },
  { key: "flow", label: "流程与绑定", state: "blocked", blockedHint: "先建块目录" },
  { key: "release", label: "发布就绪", state: "todo" },
];

describe("步骤条（stepbar）", () => {
  it("自由模式——五态渲染 + blocked 点击上报 + warn 角标", () => {
    const onStepClick = vi.fn();
    render(<Stepbar steps={steps} onStepClick={onStepClick} />);
    for (const label of ["类型配置", "表结构建模", "表单设计", "流程与绑定", "发布就绪"]) {
      expect(screen.getByText(label)).toBeTruthy();
    }
    expect(screen.getByLabelText("存在跨域预警")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /流程与绑定/ }));
    expect(onStepClick).toHaveBeenCalled();
    expect(onStepClick).toHaveBeenCalledWith(expect.objectContaining({ key: "flow" }), 3);
  });

  it("硬锁向导模式——未解锁步锁定禁点", () => {
    const onStepClick = vi.fn();
    render(<Stepbar steps={steps} mode="wizard" unlockedThrough={2} onStepClick={onStepClick} />);
    // 已解锁步（index ≤ 2）可点
    fireEvent.click(screen.getByRole("button", { name: /表单设计/ }));
    expect(onStepClick).toHaveBeenCalledTimes(1);
    // 未解锁步禁点（blocked/todo → locked 渲染）
    const flow = screen.getByRole("button", { name: /流程与绑定/ });
    expect(flow.getAttribute("aria-disabled")).toBe("true");
    fireEvent.click(flow);
    expect(onStepClick).toHaveBeenCalledTimes(1);
  });

  it("迷你态——current 高亮 + 向导形锁定 chip", () => {
    const onStepClick = vi.fn();
    const { rerender } = render(
      <StepbarMini
        steps={steps}
        currentKey="form"
        wizard
        unlockedThrough={2}
        onStepClick={onStepClick}
      />,
    );
    // 向导形：已解锁步（index ≤ 2）warn 角标保留、锁定步（后续）不渲染
    expect(screen.getByText("⚠")).toBeTruthy();
    // 锁定 chip 点击不上报
    fireEvent.click(screen.getByText("发布就绪"));
    expect(onStepClick).not.toHaveBeenCalled();
    rerender(<StepbarMini steps={steps} currentKey="form" onStepClick={onStepClick} />);
    // 自由形 warn 角标恢复
    expect(screen.getByText("⚠")).toBeTruthy();
  });
});

describe("弹窗与提示", () => {
  it("Dialog——开启渲染 + 关闭回调", () => {
    const onOpenChange = vi.fn();
    render(
      <Dialog open onOpenChange={onOpenChange} title="发布结果" hint="form_abc">
        <div>全绿</div>
      </Dialog>,
    );
    expect(screen.getByText("发布结果")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "关闭" }));
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it("toast——出现与自动消失", () => {
    vi.useFakeTimers();
    try {
      clearToasts();
      render(<ToastHost />);
      act(() => {
        toast("已保存", "success");
      });
      expect(screen.getByText("已保存")).toBeTruthy();
      act(() => {
        vi.advanceTimersByTime(3600);
      });
      expect(screen.queryByText("已保存")).toBeNull();
    } finally {
      clearToasts();
      vi.useRealTimers();
    }
  });
});
