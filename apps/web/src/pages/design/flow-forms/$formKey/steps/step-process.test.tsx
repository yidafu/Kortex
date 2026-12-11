// 步④ 流程图组件测试（左右双栏——画布 chunk 以 vi.mock 桩替代：只验宿主侧契约：
// 会话上抛消费〔右栏属性面板 + 大纲高亮〕/ 点大纲行 = 画布定位选中 / 侧栏卡次序 / 未绑·坏键态降级）。
// 画布本体（真 bpmn-js）契约见 @kortex/flow-canvas 包内测试；绑定/创建表单链见 workbench.test.tsx。
import { initLocale } from "@kortex/i18n";
import { stubFetch, type StubFetchHandle } from "@kortex/test-utils/stub-fetch";
import { ToastHost } from "@kortex/ui";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { beforeAll, beforeEach, afterEach, describe, expect, it, vi } from "vitest";
import { StepProcess } from "./step-process";
import type { FlowFormDetail } from "../../api";

// 画布 chunk 桩的会话通道（桩画布挂载时登记 onSessionChange；用例经 emit 模拟画布选中上抛）
const canvasHub = vi.hoisted(() => ({
  emit: null as ((session: unknown) => void) | null,
  modeler: null as unknown,
}));

vi.mock("@kortex/flow-canvas", async () => {
  const { createElement, useEffect } = await import("react");
  return {
    // 画布桩：挂载 = 建模器就绪上抛；卸载 = 会话复位（与真 FlowCanvas externalProperties 契约一致）
    default: (props: { onSessionChange?: (session: unknown) => void }) => {
      const { onSessionChange } = props;
      useEffect(() => {
        canvasHub.emit = onSessionChange ?? null;
        onSessionChange?.({ modeler: canvasHub.modeler, selected: null });
        return () => onSessionChange?.({ modeler: null, selected: null });
      }, [onSessionChange]);
      return createElement("div", { "data-testid": "flow-canvas-stub" });
    },
    // 外置属性面板桩：按选中元素 id 出标记（宿主把会话里的 modeler/selected 递到面板即过；
    // element = null = 无选中 → 宿主传 process 配置态）
    FlowNodeProperties: (props: { element: { id: string } | null }) =>
      createElement("div", null, `PROPERTIES:${props.element?.id ?? "process"}`),
  };
});

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const node = (nodeKey: string, nodeName: string, blocks: string[] = []) => ({
  nodeKey,
  nodeName,
  nodeType: "userTask",
  blocks: blocks.map((blockKey) => ({ blockKey, mode: "EDIT" })),
});

/** 详情夹具（wire 形态照 workbench.test——processDefKey 键缺席 = 未绑） */
function detail(overrides: { processDefKey?: string; nodes?: ReturnType<typeof node>[] } = {}) {
  const { processDefKey = "device-apply-flow", nodes } = overrides;
  const summary: Record<string, unknown> = {
    formKey: "device-change",
    name: "设备异动申请",
    woTypeCode: "010204",
    status: "DRAFT",
    latestReleaseVersion: null,
    updatedAt: "2026-11-14T10:00:00Z",
  };
  if (processDefKey !== "") summary.processDefKey = processDefKey;
  return {
    summary,
    tableGroup: { tables: [], versionNo: 0 },
    blocks: [],
    processDraft: "<bpmn/>",
    processDraftVersionNo: 3,
    nodeBindings: nodes ?? [node("task-apply", "填写申请", ["basic"]), node("task-review", "审核")],
    nodeDispatchers: [],
    readiness: [1, 2, 3, 4, 5, 6, 7].map((step) => ({
      step: String(step),
      ready: true,
      reason: "",
    })),
  } as unknown as FlowFormDetail;
}

/** 建模器桩：elementRegistry / selection / canvas 三服务（真 bpmn-js 服务名） */
function fakeModeler(elements: Record<string, { id: string }>) {
  const select = vi.fn();
  const scrollToElement = vi.fn();
  return {
    select,
    scrollToElement,
    modeler: {
      get(type: string) {
        if (type === "elementRegistry") return { get: (id: string) => elements[id] };
        if (type === "selection") return { select };
        if (type === "canvas") return { scrollToElement };
        throw new Error(`unexpected service: ${type}`);
      },
    },
  };
}

const emit = (session: unknown) =>
  act(() => {
    canvasHub.emit?.(session);
  });

let stub: StubFetchHandle;

function mount(value: FlowFormDetail, onNext?: () => void) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <ToastHost />
      <StepProcess formKey="device-change" detail={value} onNext={onNext} />
    </QueryClientProvider>,
  );
}

/** 右栏滚动容器——经「本步达标」卡定位（两态常在，卡为栏直接子节点） */
function railOf(): HTMLElement {
  const card = screen.getByRole("heading", { name: "本步达标" }).closest<HTMLElement>("section");
  if (card === null) throw new Error("本步达标卡缺席");
  const rail = card.parentElement;
  if (rail === null) throw new Error("右栏结构不符（本步达标卡 = 栏直接子节点）");
  return rail;
}

/** 属性卡包装位（栏首子节点——「选中必见」滚动联动的测量锚；无选中 = 流程配置标题） */
function propsWrapperOf(rail: HTMLElement): HTMLElement {
  const wrapper = rail.firstElementChild as HTMLElement | null;
  const title = wrapper?.querySelector("h3")?.textContent;
  if (wrapper === null || (title !== "节点属性" && title !== "流程配置")) {
    throw new Error("属性卡不在栏首");
  }
  return wrapper;
}

const headingsOf = (container: HTMLElement) =>
  within(container)
    .getAllByRole("heading")
    .map((heading) => heading.textContent);

beforeAll(async () => {
  await initLocale();
});

beforeEach(() => {
  stub = stubFetch();
  stub.on("GET", /\/api\/process-definitions\?/, () =>
    envelope({ items: [], page: 1, size: 200, total: 0, totalPages: 0 }),
  );
});

afterEach(() => {
  stub.restore();
  canvasHub.emit = null;
  canvasHub.modeler = null;
  vi.restoreAllMocks();
});

describe("StepProcess（步④ 流程图——左右双栏）", () => {
  it("左右双栏：画布在中区、右栏单侧栏自上而下 = 属性卡（无选中 = 流程配置）→ 节点大纲 → 流程绑定 → 本步达标；动作条常驻", async () => {
    canvasHub.modeler = {};
    mount(detail(), () => {});
    const canvas = await screen.findByTestId("flow-canvas-stub");
    const rail = railOf();
    // 右栏四卡同栏、次序即信息架构；画布不在栏内且 DOM 序先于栏（左画布 / 右侧栏）
    expect(headingsOf(rail)).toEqual(["流程配置", "节点大纲", "流程绑定", "本步达标"]);
    expect(rail.contains(canvas)).toBe(false);
    expect(canvas.compareDocumentPosition(rail) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    // 未选中：属性卡 = process 级配置（宿主把 null 元素递给外置面板；lazy chunk 异步装载）
    expect(await within(rail).findByText("PROPERTIES:process")).toBeTruthy();
    const applyRow = within(rail).getByRole("button", { name: /task-apply/ });
    expect(applyRow.textContent).toContain("填写申请");
    expect(applyRow.textContent).toContain("用户任务");
    expect(applyRow.textContent).toContain("1 块");
    expect(applyRow.getAttribute("aria-pressed")).toBe("false");
    expect(screen.getByRole("button", { name: "下一步：节点 × 块 →" })).toBeTruthy();
  });

  it("画布选中上抛 → 右栏属性面板换节点 + 卡头出元素名 + 大纲行高亮同步；取消选中回空态", async () => {
    const modeler = {};
    canvasHub.modeler = modeler;
    mount(detail());
    await screen.findByTestId("flow-canvas-stub");

    emit({
      modeler,
      selected: { id: "task-apply", businessObject: { $type: "bpmn:UserTask", name: "填写申请" } },
    });
    expect(await screen.findByText("PROPERTIES:task-apply")).toBeTruthy();
    // 卡头上下文 = 元素名
    expect(propsWrapperOf(railOf()).textContent).toContain("节点属性填写申请");
    expect(screen.getByRole("button", { name: /task-apply/ }).getAttribute("aria-pressed")).toBe(
      "true",
    );
    expect(screen.getByRole("button", { name: /task-review/ }).getAttribute("aria-pressed")).toBe(
      "false",
    );

    // 无名元素（网关等）卡头回落元素 id；大纲无此节点 = 全不高亮
    emit({
      modeler,
      selected: { id: "Gateway_1", businessObject: { $type: "bpmn:ExclusiveGateway" } },
    });
    expect(await screen.findByText("PROPERTIES:Gateway_1")).toBeTruthy();
    expect(propsWrapperOf(railOf()).textContent).toContain("节点属性Gateway_1");
    expect(screen.getByRole("button", { name: /task-apply/ }).getAttribute("aria-pressed")).toBe(
      "false",
    );

    // 取消选中 → 属性面板回 process 级配置（不再卸载成空态）
    emit({ modeler, selected: null });
    expect(await screen.findByText("PROPERTIES:process")).toBeTruthy();
    expect(propsWrapperOf(railOf()).textContent).toContain("流程配置");
  });

  it("点大纲行 = 画布选中并滚入视口（nodeKey = 元素 id）；节点已不在画布〔投影陈旧〕静默 no-op", async () => {
    const fake = fakeModeler({
      "task-apply": { id: "task-apply" },
      "task-review": { id: "task-review" },
    });
    canvasHub.modeler = fake.modeler;
    const view = mount(detail());
    await screen.findByTestId("flow-canvas-stub");

    fireEvent.click(screen.getByRole("button", { name: /task-review/ }));
    expect(fake.select).toHaveBeenCalledTimes(1);
    expect(fake.select).toHaveBeenCalledWith({ id: "task-review" });
    expect(fake.scrollToElement).toHaveBeenCalledWith({ id: "task-review" });
    fireEvent.click(screen.getByRole("button", { name: /task-apply/ }));
    expect(fake.select).toHaveBeenLastCalledWith({ id: "task-apply" });

    // 投影里的节点已从草稿删除（存草稿前投影未刷新）——注册表查无此元素：不选不滚不抛
    const stale = fakeModeler({});
    canvasHub.modeler = stale.modeler;
    view.unmount();
    mount(detail({ nodes: [node("ghost", "幽灵节点")] }));
    await screen.findByTestId("flow-canvas-stub");
    fireEvent.click(screen.getByRole("button", { name: /ghost/ }));
    expect(stale.select).not.toHaveBeenCalled();
    expect(stale.scrollToElement).not.toHaveBeenCalled();
  });

  it("选中变化时属性卡头被滚出侧栏视口 → 侧栏回顶；仍可见则不动阅读位置", async () => {
    canvasHub.modeler = {};
    mount(detail());
    await screen.findByTestId("flow-canvas-stub");
    const wrapper = propsWrapperOf(railOf());
    const rail = wrapper.parentElement;
    if (rail === null) throw new Error("栏缺席");
    // jsdom 无布局：按元素身份造 rect（栏顶恒 0；包装位 top 可切）
    let wrapperTop = 40;
    vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (
      this: Element,
    ) {
      return { top: this === wrapper ? wrapperTop : 0 } as DOMRect;
    });
    const modeler = canvasHub.modeler;
    rail.scrollTop = 160;
    emit({ modeler, selected: { id: "task-apply", businessObject: { $type: "bpmn:UserTask" } } });
    // 卡头可见 → 不滚
    expect(rail.scrollTop).toBe(160);
    wrapperTop = -24;
    emit({ modeler, selected: { id: "task-review", businessObject: { $type: "bpmn:UserTask" } } });
    await waitFor(() => {
      expect(rail.scrollTop).toBe(0);
    });
  });

  it("未绑定态：画布位 = 空态引导，右栏 = 创建 / 绑定流程 + 本步达标（不出属性 / 大纲卡）", () => {
    mount(detail({ processDefKey: "" }));
    expect(screen.getByText("还没有可编辑的流程图")).toBeTruthy();
    expect(screen.queryByTestId("flow-canvas-stub")).toBeNull();
    expect(headingsOf(railOf())).toEqual(["创建 / 绑定流程", "本步达标"]);
  });

  it("已绑坏键（非 kebab-case）：画布不可装载提示，右栏不出属性 / 大纲卡", () => {
    mount(detail({ processDefKey: "测试流程" }));
    expect(
      screen.getByText("已绑流程键 测试流程 不合法（须 kebab-case）——画布不可装载"),
    ).toBeTruthy();
    expect(screen.queryByTestId("flow-canvas-stub")).toBeNull();
    expect(headingsOf(railOf())).toEqual(["流程绑定", "本步达标"]);
  });
});
