import { describe, expect, test } from "vitest";
import { KortexI18nProvider } from "./i18n";

/**
 * 交互控件中文化：替换弹窗（label）与上下文板（title）的低优先级 updater 映射——
 * 只替换命中文案，action/active 等字段原样保留，未命中保留原文。
 */

interface Provider {
  getPopupMenuEntries?(
    target: unknown,
  ): (entries: Record<string, Record<string, unknown>>) => Record<string, Record<string, unknown>>;
  getContextPadEntries?(
    target: unknown,
  ): (entries: Record<string, Record<string, unknown>>) => Record<string, Record<string, unknown>>;
  getMultiElementContextPadEntries?(
    target: unknown,
  ): (entries: Record<string, Record<string, unknown>>) => Record<string, Record<string, unknown>>;
}

function buildProvider() {
  const popupRegistrations: Array<{ id: string; priority: number; provider: Provider }> = [];
  const padRegistrations: Array<{ priority: number; provider: Provider }> = [];
  const opened: Array<{ providerId: string; title?: string }> = [];
  const popupMenu = {
    registerProvider(id: string, priority: number, provider: Provider) {
      popupRegistrations.push({ id, priority, provider });
    },
    open(
      _target: unknown,
      providerId: string,
      _position: unknown,
      options?: { title?: string; width?: string; search?: boolean },
    ) {
      opened.push({ providerId, title: options?.title });
    },
  };
  const contextPad = {
    registerProvider(priority: number, provider: Provider) {
      padRegistrations.push({ priority, provider });
    },
  };
  new KortexI18nProvider(popupMenu, contextPad);
  return { popupRegistrations, padRegistrations, opened, popupMenu };
}

describe("KortexI18nProvider（替换弹窗 + 上下文板中文化）", () => {
  test("按 id 'bpmn-replace' 低优先级(500)定向挂载弹窗映射，上下文板同优先级", () => {
    const { popupRegistrations, padRegistrations } = buildProvider();
    expect(popupRegistrations).toEqual([
      { id: "bpmn-replace", priority: 500, provider: expect.anything() },
    ]);
    expect(padRegistrations).toEqual([{ priority: 500, provider: expect.anything() }]);
  });

  test("替换弹窗 label 映射：命中即换，action 引用不变，未命中保留原文", () => {
    const { popupRegistrations } = buildProvider();
    const updater = popupRegistrations[0]?.provider.getPopupMenuEntries?.({});
    expect(typeof updater).toBe("function");
    const action = () => "replace";
    const entries = updater?.({
      "replace-with-user-task": { label: "User task", className: "bpmn-icon-user-task", action },
      "replace-with-unknown": { label: "Mystery element", action },
    });
    expect(entries?.["replace-with-user-task"]).toEqual({
      label: "用户任务",
      className: "bpmn-icon-user-task",
      action,
    });
    expect(entries?.["replace-with-unknown"]?.label).toBe("Mystery element");
  });

  test("替换弹窗覆盖元素/连线/多实例三类文案", () => {
    const { popupRegistrations } = buildProvider();
    const updater = popupRegistrations[0]?.provider.getPopupMenuEntries?.({});
    const entries = updater?.({
      a: { label: "Exclusive gateway" },
      b: { label: "Conditional flow" },
      c: { label: "Parallel multi-instance" },
      d: { label: "Boundary event" },
    });
    expect(entries?.a?.label).toBe("排他网关");
    expect(entries?.b?.label).toBe("条件流");
    expect(entries?.c?.label).toBe("并行多实例");
    expect(entries?.d?.label).toBe("边界事件");
  });

  test("上下文板 title 映射：追加/改类型/删除/连线全中文", () => {
    const { padRegistrations } = buildProvider();
    const provider = padRegistrations[0]?.provider;
    const updater = provider?.getContextPadEntries?.({});
    const entries = updater?.({
      "append.append-task": { title: "Append task", action: {} },
      replace: { title: "Change element", action: {} },
      delete: { title: "Delete", action: {} },
      connect: { title: "Connect to other element", action: {} },
      "keep-me": { title: "Lane header", action: {} },
    });
    expect(entries?.["append.append-task"]?.title).toBe("追加任务");
    expect(entries?.replace?.title).toBe("改变类型");
    expect(entries?.delete?.title).toBe("删除");
    expect(entries?.connect?.title).toBe("连接到其他元素");
    expect(entries?.["keep-me"]?.title).toBe("Lane header");
  });

  test("多选上下文板同样映射（批量删除等）", () => {
    const { padRegistrations } = buildProvider();
    const updater = padRegistrations[0]?.provider.getMultiElementContextPadEntries?.([{}]);
    const entries = updater?.({ delete: { title: "Delete", action: {} } });
    expect(entries?.delete?.title).toBe("删除");
  });

  test("弹窗标题经 open 包装翻译（bpmn-replace 限定），其余弹窗不动", () => {
    const { popupMenu, opened } = buildProvider();
    const config1: { title?: string } = { title: "Change element" };
    popupMenu.open({}, "bpmn-replace", {}, config1);
    expect(config1.title).toBe("改变类型");
    const config2: { title?: string } = { title: "Set color" };
    popupMenu.open({}, "bpmn-color-picker", {}, config2);
    expect(config2.title).toBe("Set color");
    popupMenu.open({}, "bpmn-replace", {}, {});
    expect(opened).toHaveLength(3);
  });
});
