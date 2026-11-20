import { describe, expect, test, vi } from "vitest";
import { createKortexModeler } from "./modeler";
import { KortexPaletteProvider } from "./palette";

/**
 * 组件栏双路径验证：纯 stub 断言条目构造与创建动作；真实建模器冒烟断言
 * 低优先级 updater 已整体替换内置条目。
 */

interface Entry {
  group?: string;
  title?: string;
  html?: string;
  action: Record<string, (event: Event, autoActivate: boolean) => void>;
}
type Entries = Record<string, Entry>;

/** 触发条目动作(Record 索引在 noUncheckedIndexedAccess 下为可选) */
function trigger(
  entry: Entry | undefined,
  action: string,
  event: Event,
  autoActivate = false,
): void {
  entry?.action[action]?.(event, autoActivate);
}

function makeStubs() {
  const registered: Array<{ priority: number; provider: unknown }> = [];
  const palette = {
    registerProvider(priority: number, provider: unknown) {
      registered.push({ priority, provider });
    },
  };
  const created: Array<Record<string, unknown>> = [];
  const elementFactory = {
    createShape(attrs: Record<string, unknown>) {
      created.push(attrs);
      return { id: `shape_${created.length}`, ...attrs };
    },
  };
  const started: Array<{ shape: unknown; context?: { autoActivate?: boolean } }> = [];
  const create = {
    start(_event: Event, shape: unknown, context?: { autoActivate?: boolean }) {
      started.push({ shape, context });
    },
  };
  const zooms: Array<number | string> = [];
  const canvasContainer = document.createElement("div");
  const canvas = {
    zoom(scale?: number | string) {
      if (scale !== undefined) zooms.push(scale);
    },
    getContainer() {
      return canvasContainer;
    },
  };
  const activated: Event[] = [];
  const lassoTool = {
    activateSelection(event?: Event) {
      if (event) activated.push(event);
    },
  };
  const moddle = {
    create(type: string, attrs?: Record<string, unknown>) {
      return { __moddle: type, ...attrs };
    },
  };
  const destroyHandlers: Array<() => void> = [];
  const eventBus = {
    on(_event: string, handler: () => void) {
      destroyHandlers.push(handler);
    },
  };
  return {
    palette,
    registered,
    elementFactory,
    created,
    create,
    started,
    canvas,
    canvasContainer,
    zooms,
    lassoTool,
    activated,
    moddle,
    eventBus,
    destroyHandlers,
    destroy() {
      for (const handler of destroyHandlers) handler();
    },
  };
}

function buildProvider() {
  const stubs = makeStubs();
  const provider = new KortexPaletteProvider(
    stubs.eventBus as unknown as import("diagram-js/lib/core/EventBus").default,
    stubs.palette,
    stubs.create,
    stubs.elementFactory,
    stubs.lassoTool,
    stubs.canvas,
    stubs.moddle,
  );
  const updater = provider.getPaletteEntries();
  expect(typeof updater).toBe("function");
  // updater 语义:接收内置 palette 产出的 entries,整体丢弃返回 Kortex 条目
  const entries = updater({ "create.start-event": { action: {} } }) as Entries;
  return { stubs, entries };
}

describe("KortexPaletteProvider（左侧组件栏）", () => {
  test("低优先级(500)注册,updater 整体替换内置条目", () => {
    const { stubs, entries } = buildProvider();
    expect(stubs.registered).toEqual([{ priority: 500, provider: expect.anything() }]);
    expect(entries["create.start-event"]).toBeUndefined();
    expect(Object.keys(entries).every((id) => id.startsWith("kx-"))).toBe(true);
  });

  test("四组条目齐全:工具条 + 事件/任务/网关(中文标题行 + 卡片)", () => {
    const { entries } = buildProvider();
    expect(Object.keys(entries)).toEqual([
      "kx-zoom-in",
      "kx-zoom-out",
      "kx-lasso",
      "kx-heading-kx-event",
      "kx-create-start-event",
      "kx-create-end-event",
      "kx-heading-kx-task",
      "kx-create-user-task",
      "kx-create-service-task",
      "kx-create-multi-user-task",
      "kx-create-subprocess",
      "kx-heading-kx-gateway",
      "kx-create-xor-gateway",
      "kx-create-parallel-gateway",
    ]);
    for (const heading of ["kx-heading-kx-event", "kx-heading-kx-task", "kx-heading-kx-gateway"]) {
      expect(entries[heading]?.html).toContain("entry kx-palette-heading");
    }
    expect(entries["kx-heading-kx-event"]?.html).toContain("事件");
    expect(entries["kx-heading-kx-task"]?.html).toContain("任务");
    expect(entries["kx-heading-kx-gateway"]?.html).toContain("网关");
    // 卡片形态:根元素保留 .entry 类(事件委托),可拖拽,图标+中文标签
    expect(entries["kx-create-user-task"]?.html).toContain(
      'class="entry kx-palette-card" draggable="true"',
    );
    expect(entries["kx-create-user-task"]?.html).toContain("bpmn-icon-user-task");
    expect(entries["kx-create-user-task"]?.html).toContain("用户任务");
    expect(entries["kx-create-user-task"]?.title).toBe("创建用户任务");
    expect(entries["kx-zoom-in"]?.html).toContain("kx-palette-tool");
    expect(entries["kx-zoom-in"]?.title).toBe("放大");
  });

  test("边界事件不进组件栏(必须挂接宿主——创建入口收口在上下文板挂接 provider)", () => {
    const { entries } = buildProvider();
    expect(entries["kx-boundary-placeholder"]).toBeUndefined();
  });

  test("创建动作:click 进入放置模式(autoActivate),dragstart 直接拖拽", () => {
    const { stubs, entries } = buildProvider();
    const event = new Event("click");
    trigger(entries["kx-create-start-event"], "click", event, true);
    expect(stubs.created[0]?.type).toBe("bpmn:StartEvent");
    expect(stubs.started[0]?.context).toEqual({ autoActivate: true });

    trigger(entries["kx-create-end-event"], "dragstart", event);
    expect(stubs.created[1]?.type).toBe("bpmn:EndEvent");
    expect(stubs.started[1]?.context).toBeUndefined();
  });

  test("会签·多实例:创建带非顺序 MultiInstanceLoopCharacteristics 的用户任务", () => {
    const { stubs, entries } = buildProvider();
    trigger(entries["kx-create-multi-user-task"], "click", new Event("click"), true);
    const attrs = stubs.created[0] as Record<string, unknown>;
    expect(attrs.type).toBe("bpmn:UserTask");
    expect(attrs.loopCharacteristics).toEqual({
      __moddle: "bpmn:MultiInstanceLoopCharacteristics",
      isSequential: false,
    });
  });

  test("嵌入子流程以展开形态创建", () => {
    const { stubs, entries } = buildProvider();
    trigger(entries["kx-create-subprocess"], "dragstart", new Event("dragstart"));
    expect(stubs.created[0]?.type).toBe("bpmn:SubProcess");
    expect(stubs.created[0]?.isExpanded).toBe(true);
  });

  test("工具条:缩放走 canvas.zoom,框选激活 lasso 工具(activateSelection,同上游 palette)", () => {
    const { stubs, entries } = buildProvider();
    try {
      trigger(entries["kx-zoom-in"], "click", new Event("click"), true);
      trigger(entries["kx-zoom-out"], "click", new Event("click"), true);
      expect(stubs.zooms).toEqual([1.1, 1 / 1.1]);
      const event = new Event("click");
      trigger(entries["kx-lasso"], "click", event, true);
      expect(stubs.activated).toEqual([event]);
    } finally {
      stubs.destroy();
    }
  });

  test("palette 悬停滚轮不缩放画布(捕获阶段拦下,容器收不到)", () => {
    const { stubs } = buildProvider();
    try {
      document.body.appendChild(stubs.canvasContainer);
      const paletteEl = document.createElement("div");
      const entry = document.createElement("div");
      paletteEl.className = "djs-palette";
      entry.className = "entry";
      paletteEl.appendChild(entry);
      stubs.canvasContainer.appendChild(paletteEl);
      const canvasWheel = vi.fn();
      stubs.canvasContainer.addEventListener("wheel", canvasWheel);
      entry.dispatchEvent(
        new WheelEvent("wheel", { bubbles: true, cancelable: true, deltaY: 120 }),
      );
      // ZoomScroll 的容器级 wheel 监听被捕获阶段 stopPropagation 拦下
      expect(canvasWheel).not.toHaveBeenCalled();
      // palette 外的滚轮照常放行(画布缩放不受影响)
      stubs.canvasContainer.dispatchEvent(
        new WheelEvent("wheel", { bubbles: false, cancelable: true, deltaY: 120 }),
      );
      expect(canvasWheel).toHaveBeenCalledTimes(1);
    } finally {
      stubs.canvasContainer.remove();
      stubs.destroy();
    }
  });
});

describe("组件栏接线(真实建模器)", () => {
  test("createKortexModeler 的 palette 条目已被 Kortex 组件栏替换", async () => {
    const modeler = createKortexModeler();
    try {
      const entries = modeler.get<{ getEntries(): Entries }>("palette", true).getEntries();
      expect(Object.keys(entries)).toContain("kx-create-user-task");
      expect(Object.keys(entries)).not.toContain("create.start-event");
    } finally {
      modeler.destroy();
    }
  });

  /**
   * 拖拽语义契约：diagram-js palette 的拖拽设计就是「entry 根 draggable=true 发起原生拖拽 →
   * 容器 dragstart 委托转发 entry action → dragging.init 对原生 dragstart preventDefault 收编，
   * 转 document mousemove 跟踪」。本用例在真实 DOM 上派发事件钉死该链路：根元素形态
   * （.entry + draggable + 子元素可命中）与 dragstart/click 两路委托都须到达 create.start
   * ——防止未来 palette DOM 重构破坏委托（jsdom 不复现原生拖拽手势，但事件委托层完全等价）。
   */
  test("卡片根形态 .entry + draggable=true,子元素 dragstart/click 经容器委托触发 create.start", () => {
    const container = document.createElement("div");
    document.body.appendChild(container);
    const modeler = createKortexModeler();
    try {
      modeler.attachTo(container);
      const paletteEl = container.querySelector(".djs-palette");
      expect(paletteEl).not.toBeNull();
      // 根元素形态契约：.entry 类(容器委托按它命中,data-action 落根)+ draggable=true
      // (与内置 palette 默认 entry 同款)+ 图标/标签子元素可作事件起点
      const card = paletteEl?.querySelector('[data-action="kx-create-user-task"]');
      expect(card).not.toBeNull();
      expect(card?.classList.contains("entry")).toBe(true);
      expect(card?.getAttribute("draggable")).toBe("true");
      expect(card?.getAttribute("data-action")).toBe("kx-create-user-task");
      expect(card?.querySelector(".kx-palette-icon")).not.toBeNull();
      expect(card?.querySelector(".kx-palette-label")).not.toBeNull();
      // 边界事件不进组件栏(挂接型元素——入口在上下文板)
      expect(paletteEl?.querySelector('[data-action="kx-boundary-placeholder"]')).toBeNull();

      const createStart = vi.fn();
      modeler.on("create.start", createStart);

      // 从子元素派发(委托须 closest 解析回根 entry):dragstart 走拖拽创建,
      // click 走即点即拖——两路都直达 create.start
      const icon = card?.querySelector(".kx-palette-icon");
      icon?.dispatchEvent(new MouseEvent("dragstart", { bubbles: true, cancelable: true }));
      const label = card?.querySelector(".kx-palette-label");
      label?.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true }));
      expect(createStart).toHaveBeenCalledTimes(2);
    } finally {
      // destroy 级联 cancel 活动拖拽:回收 document 级 mousemove/mouseup 监听
      modeler.destroy();
      container.remove();
    }
  });
});
