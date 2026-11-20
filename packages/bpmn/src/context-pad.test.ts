import { describe, expect, test } from "vitest";
import { APPEND_USER_TASK_TITLE, KortexContextPadProvider } from "./context-pad";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";
import { createKortexModeler, exportXml, importXml } from "./modeler";

/**
 * 上下文板两条收口：`append.append-task` 覆写为用户任务（内置条目建通用任务 `bpmn:Task`，
 * 引擎侧自动跳过活动无人办理——顺「追加」画出来的审批节点被静默越过）+ 挂接边界事件条目追加。
 * 纯 stub 钉死条目构造与两路动作，真实建模器钉死链路生效。
 */

type Entry = {
  group?: string;
  className?: string;
  title?: string;
  html?: string;
  action: Record<string, (event?: Event, target?: unknown) => void>;
};
type Entries = Record<string, Entry>;

function makeStubs() {
  const registered: Array<{ priority: number; provider: unknown }> = [];
  const contextPad = {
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
  const appended: Array<{ element: unknown; shape: unknown }> = [];
  const autoPlace = {
    append(element: unknown, shape: unknown) {
      appended.push({ element, shape });
      return shape;
    },
  };
  const started: Array<{ shape: unknown; context?: { source?: unknown } }> = [];
  const create = {
    start(_event: Event | undefined, shape: unknown, context?: { source?: unknown }) {
      started.push({ shape, context });
    },
  };
  const shapeOps: Array<{ position: Record<string, number>; host: unknown }> = [];
  const modeling = {
    createShape(_shape: unknown, position: Record<string, number>, host: unknown) {
      shapeOps.push({ position, host });
      return _shape;
    },
  };
  return {
    contextPad,
    registered,
    elementFactory,
    created,
    autoPlace,
    appended,
    create,
    started,
    modeling,
    shapeOps,
  };
}

function buildProvider() {
  const stubs = makeStubs();
  const provider = new KortexContextPadProvider(
    stubs.contextPad,
    stubs.modeling,
    stubs.elementFactory,
    stubs.autoPlace,
    stubs.create,
  );
  const updater = provider.getContextPadEntries({
    businessObject: { $type: "bpmn:UserTask" },
    x: 100,
    y: 100,
    width: 100,
    height: 80,
  });
  return { stubs, updater };
}

const BUILT_IN_APPEND_TASK: Entry = {
  group: "model",
  className: "bpmn-icon-task",
  title: "Append task",
  action: {
    click: () => {},
    dragstart: () => {},
  },
};

describe("KortexContextPadProvider · 追加任务改建用户任务", () => {
  test("低优先级(500)注册；内置 append.append-task 覆写为用户任务条目", () => {
    const { stubs, updater } = buildProvider();
    expect(stubs.registered).toEqual([{ priority: 500, provider: expect.anything() }]);
    const entries = updater({ "append.append-task": BUILT_IN_APPEND_TASK });
    const entry = entries["append.append-task"];
    expect(entry?.className).toBe("bpmn-icon-user-task");
    expect(entry?.title).toBe(APPEND_USER_TASK_TITLE);
    // 内置条目的其他字段（group 等）原样保留，仅换类型相关表现
    expect(entry?.group).toBe("model");
  });

  test("click 经 autoPlace 自动连线落位、dragstart 经 create 跟手拖拽，均建 bpmn:UserTask", () => {
    const { stubs, updater } = buildProvider();
    const entries = updater({ "append.append-task": BUILT_IN_APPEND_TASK });
    const entry = entries["append.append-task"];
    const host = { id: "Task_1" };
    const event = new Event("click");

    entry?.action.click?.(event, host);
    expect(stubs.created[0]?.type).toBe("bpmn:UserTask");
    expect(stubs.appended).toEqual([
      { element: host, shape: expect.objectContaining({ type: "bpmn:UserTask" }) },
    ]);

    entry?.action.dragstart?.(event, host);
    expect(stubs.created[1]?.type).toBe("bpmn:UserTask");
    expect(stubs.started[0]?.context).toEqual({ source: host });
  });

  test("内置条目缺席（末端事件等）时不补条目", () => {
    const { updater } = buildProvider();
    const entries = updater({ "append.end-event": { action: {} } });
    expect(entries["append.append-task"]).toBeUndefined();
    expect(Object.keys(entries)).toContain("append.end-event");
  });

  test("宿主型图元追加「挂接边界事件」条目（挂到宿主底边中点）", () => {
    const { stubs, updater } = buildProvider();
    const entries = updater({});
    expect(Object.keys(entries)).toContain("kx-attach-boundary-event");
    expect(entries["kx-attach-boundary-event"]?.title).toBe("挂接边界事件");

    entries["kx-attach-boundary-event"]?.action.click?.();
    expect(stubs.shapeOps).toHaveLength(1);
    expect(stubs.shapeOps[0]?.position).toEqual({ x: 150, y: 180 });
  });
});

interface RegistryElement {
  id: string;
  businessObject: { $type?: string };
}

describe("上下文板接线（真实建模器）", () => {
  test("内置「追加任务」条目在真实建模器上已建用户任务（导出 XML 落 bpmn:userTask）", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
      const pad = modeler.get<{ getEntries(target: unknown): Entries }>("contextPad", true);
      const task = registry.get("Task_1");

      const entries = pad.getEntries(task);
      const entry = entries["append.append-task"];
      expect(entry?.className).toBe("bpmn-icon-user-task");
      // 文案经 KortexI18nProvider 二次映射：中文语境出中文
      expect(entry?.title).toBe("追加用户任务");

      entry?.action.click?.(undefined, task);
      const xml = await exportXml(modeler);
      expect(xml).toContain("<bpmn:userTask");
      // 覆写后不应再产出通用任务（内置条目原类型）
      expect(xml).not.toContain("<bpmn:task ");
    } finally {
      modeler.destroy();
    }
  });

  test("网关（非宿主）不追加挂接边界事件条目", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
      const pad = modeler.get<{ getEntries(target: unknown): Entries }>("contextPad", true);
      const gateway = { id: "Gateway_1", businessObject: { $type: "bpmn:ExclusiveGateway" } };
      expect(pad.getEntries(gateway)["kx-attach-boundary-event"]).toBeUndefined();
      expect(pad.getEntries(registry.get("Task_1"))["kx-attach-boundary-event"]).toBeDefined();
    } finally {
      modeler.destroy();
    }
  });
});
