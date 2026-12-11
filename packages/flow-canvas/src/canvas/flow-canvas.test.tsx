// 流程画布面板组件测试（@kortex/flow-canvas 契约面 + 数据链——后端经 Fake FlowCanvasApi 端口替身，
// bpmn-js 真实渲染由包内 jsdom 桩链承载；std-approval 往返 = 验收样本）。
// 覆盖：装载导入 → 编辑 dirty → 保存端口入参（XML 往返保真 + CAS 游标链 + 冲突码）→
// 发布端口入参 + 幂等键 → 发布校验 ERROR / 40980 冲突降级 → 空白引导模板 → 属性轨三卡 + 连线条件 + 网关概览。
import { blankProcessXml, STD_APPROVAL_XML, type Modeler } from "@kortex/bpmn";
import { ToastHost } from "@kortex/ui";
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  FlowCanvas,
  FlowNodeProperties,
  type FlowCanvasApi,
  type FlowCanvasProps,
  type FlowCanvasSession,
  type FlowDraftSaveInput,
  type FlowDraftSaveResult,
  type FlowPublishInput,
  type FlowPublishResult,
  type FlowValidateInput,
  type FlowValidateResult,
  type SelectedShape,
} from "../index";

/** 端口替身：三个方法都是 vi.fn（用例按需覆写返回 / 拒绝，并断言入参） */
function createApi() {
  const saveDraft = vi.fn(async (input: FlowDraftSaveInput): Promise<FlowDraftSaveResult> => ({
    draftVersionNo: input.draftVersionNo + 1,
  }));
  const publish = vi.fn(async (_input: FlowPublishInput): Promise<FlowPublishResult> => ({
    published: true,
    version: 1,
    issues: [],
  }));
  const validate = vi.fn(async (_input: FlowValidateInput): Promise<FlowValidateResult> => ({
    issues: [],
  }));
  const api: FlowCanvasApi = { saveDraft, publish, validate };
  return { api, saveDraft, publish, validate };
}

afterEach(() => {
  // 本包未开 vitest globals（与 apps/web 不同）→ Testing Library 自动 cleanup 不注册；
  // 显式卸载，避免真 bpmn-js 画布跨用例叠加拖垮后续装载。
  cleanup();
  vi.restoreAllMocks();
});

type CanvasProps = Partial<FlowCanvasProps> & { api: FlowCanvasApi };

function mount(props: CanvasProps) {
  const tree = (next: CanvasProps) => (
    <>
      {/* toast = 模块态旁路 + ToastHost 渲染位（测试内独立挂载——toast.tsx 注） */}
      <ToastHost />
      <FlowCanvas
        formKey="seed-approval-sheet"
        defKey="std-approval"
        draftXml={STD_APPROVAL_XML}
        draftVersionNo={0}
        {...next}
      />
    </>
  );
  const view = render(tree(props));
  // 同容器换 prop 重渲染（宿主失效重取后换新 draftXml 的等价形态）
  return { ...view, rerenderWith: (next: CanvasProps) => view.rerender(tree(next)) };
}

/** 等画布装载与动作条就绪（导入 settle——BpmnModeler onImported 后命令链才可用） */
async function waitForCanvas() {
  await waitFor(
    () => {
      expect(document.querySelector(".djs-container")).toBeTruthy();
      expect(screen.getByRole("button", { name: "保存草稿" })).toBeTruthy();
      expect(screen.getByRole("button", { name: "发布" })).toBeTruthy();
    },
    { timeout: 10000 },
  );
}

/** 最近一次保存入参（未发出即抛——避免把「没调用」读成空对象） */
function savedInput(saveDraft: ReturnType<typeof createApi>["saveDraft"]): FlowDraftSaveInput {
  const input = saveDraft.mock.calls.at(-1)?.[0];
  if (input === undefined) throw new Error("saveDraft 未收到入参");
  return input;
}

describe("FlowCanvas（流程画布面板——数据链）", () => {
  it("std-approval 往返：装载种子 XML → 保存 → 端口入参含 kortex 扩展族与首存 CAS 游标 0", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 1 });

    mount({ api });
    await waitForCanvas();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));

    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    const body = savedInput(saveDraft);
    // 端口入参断言：XML 往返保真（std-approval 种子扩展族全在）+ 首存 CAS 游标 0
    expect(body.defKey).toBe("std-approval");
    expect(body.draftVersionNo).toBe(0);
    expect(body.bpmnXml).toContain('process id="std-approval"');
    expect(body.bpmnXml).toContain('isExecutable="true"');
    expect(body.bpmnXml).toContain('formKey="seed-approval-sheet"');
    expect(body.bpmnXml).toContain('editableBlocks="approval-opinion"');
    expect(body.bpmnXml).toContain('fixedUsers="demo-alice"');
    expect(body.bpmnXml).toContain('rejectEnabled="false"');
    // 保存成功 toast + dirty 复位（「无改动」徽标）
    await waitFor(() => {
      expect(screen.getByText("草稿已保存（v1）")).toBeTruthy();
    });
    expect(screen.getByText("无改动")).toBeTruthy();
  });

  it("编辑 → dirty 徽标翻转（commandStack.changed 事件源驱动）；连续保存 CAS 游标自链（3→4→5）", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 5 });
    const modelers: Modeler[] = [];

    mount({ api, draftVersionNo: 3, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    expect(screen.getByText("无改动")).toBeTruthy();

    // 真实建模命令（改名 approve 节点）→ commandStack.changed → dirty
    const modeler = modelers[0];
    expect(modeler).toBeTruthy();
    await waitFor(() => {
      expect(
        modeler?.get<{ get(id: string): unknown }>("elementRegistry", true).get("approve"),
      ).toBeTruthy();
    });
    const modeling = modeler?.get<{
      updateProperties(element: unknown, properties: Record<string, unknown>): unknown;
    }>("modeling", true);
    const shape = modeler
      ?.get<{ get(id: string): unknown }>("elementRegistry", true)
      .get("approve");
    modeling?.updateProperties(shape, { name: "审批改" });
    await waitFor(() => {
      expect(screen.getByText("有未保存改动")).toBeTruthy();
    });

    // 首存：游标 = prop 初值 3 → 服务端回 5
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    expect(savedInput(saveDraft).draftVersionNo).toBe(3);

    // 连续保存：本会话游标自链（5 → 不等父刷新）
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(2);
    });
    expect(savedInput(saveDraft).draftVersionNo).toBe(5);
    // 连续保存两条 toast 在 3.5s 窗口内并存（getAllByText）
    await waitFor(() => {
      expect(screen.getAllByText("草稿已保存（v5）").length).toBeGreaterThan(0);
    });
  });

  it("发布：端口入参直携 bpmnXml + 幂等键；published=true 出版本 toast 并上抛宿主", async () => {
    const { api, publish } = createApi();
    publish.mockResolvedValue({ published: true, version: 1, issues: [] });
    const published: FlowPublishResult[] = [];

    mount({ api, onPublished: (result) => published.push(result) });
    await waitForCanvas();
    fireEvent.click(screen.getByRole("button", { name: "发布" }));

    await waitFor(() => {
      expect(publish).toHaveBeenCalledTimes(1);
    });
    const input = publish.mock.calls[0]?.[0];
    if (input === undefined) throw new Error("publish 未收到入参");
    expect(input.defKey).toBe("std-approval");
    expect(input.bpmnXml).toContain('formKey="seed-approval-sheet"');
    expect(input.idempotencyKey).toBeTruthy();
    await waitFor(() => {
      expect(screen.getByText("已发布 v1")).toBeTruthy();
    });
    expect(published.map((result) => result.version)).toEqual([1]);
  });

  it("发布校验 ERROR（published:false）→ 阻断 toast 随首个 issue 且不上抛；40980 CAS 冲突出刷新提示", async () => {
    const { api, publish, saveDraft } = createApi();
    publish.mockResolvedValue({
      published: false,
      version: null,
      issues: [
        { checkId: "V2", level: "ERROR", fieldKey: "start", message: "发起节点未绑发起表单" },
        { checkId: "V5", level: "WARN", fieldKey: null, message: "warn-only" },
      ],
    });
    saveDraft.mockRejectedValue(Object.assign(new Error("conflict"), { code: 40980 }));
    const published: FlowPublishResult[] = [];

    mount({ api, onPublished: (result) => published.push(result) });
    await waitForCanvas();

    fireEvent.click(screen.getByRole("button", { name: "发布" }));
    await waitFor(() => {
      expect(screen.getByText(/发布校验未通过/)).toBeTruthy();
    });
    expect(screen.getByText(/发起节点未绑发起表单/)).toBeTruthy();
    expect(published).toEqual([]);

    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(screen.getByText(/草稿已被他处修改/)).toBeTruthy();
    });
  });

  it("无草稿（draftXml=null）装载引导空白模板：process id = defKey + isExecutable=true + formKey 预绑发起节点", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 1 });

    mount({ api, draftXml: null, draftVersionNo: null });
    await waitForCanvas();
    // 无选中态：属性轨落到 process 级配置（基本属性 + 流程级配置卡），不再是空态提示
    expect(await screen.findByRole("switch", { name: "允许撤回" })).toBeTruthy();
    expect(screen.getByText("基本属性")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));

    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    const xml = savedInput(saveDraft).bpmnXml;
    expect(xml).toContain('<bpmn:process id="std-approval" isExecutable="true">');
    expect(xml).toContain('<bpmn:startEvent id="StartEvent_1"');
    // V2_START_BINDING 首关：引导模板预绑发起表单（blankProcessXml formKey 形参）
    expect(xml).toContain('<kortex:formBinding formKey="seed-approval-sheet" />');
  });

  it("属性轨：选中 userTask 回显 kortex 扩展，改固定办理人 + 开驳回开关 → 保存 XML 保真", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 1 });
    const modelers: Modeler[] = [];

    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();

    // 选中 approve userTask（selection.changed 事件源 → 属性轨挂载）
    const modeler = modelers[0];
    expect(modeler).toBeTruthy();
    const shape = modeler
      ?.get<{ get(id: string): unknown }>("elementRegistry", true)
      .get("approve");
    modeler?.get<{ select(element: unknown): void }>("selection", true).select(shape);

    // 办理人卡回显种子值（STD_APPROVAL_XML fixedUsers="demo-alice"）
    const fixedUsersInput = await screen.findByRole("textbox", { name: "固定人员（CSV）" });
    expect((fixedUsersInput as HTMLInputElement).value).toBe("demo-alice");
    // 操作开关卡回显种子值（rejectEnabled=false / transferEnabled=false → 双关）
    const rejectSwitch = screen.getByRole("switch", { name: "允许驳回" });
    const transferSwitch = screen.getByRole("switch", { name: "允许转办" });
    expect(rejectSwitch.getAttribute("aria-checked")).toBe("false");
    expect(transferSwitch.getAttribute("aria-checked")).toBe("false");

    // 改固定办理人（blur 提交——写通道 writeKortexExtension）
    fireEvent.change(fixedUsersInput, { target: { value: "demo-alice,demo-bob" } });
    fireEvent.blur(fixedUsersInput);
    // 开驳回开关（即改即写）
    fireEvent.click(rejectSwitch);

    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    const xml = savedInput(saveDraft).bpmnXml;
    expect(xml).toContain('fixedUsers="demo-alice,demo-bob"');
    expect(xml).toContain('rejectEnabled="true"');
    expect(xml).not.toContain('rejectEnabled="false"');
  });

  it("属性轨：选中 start 节点只挂表单绑定卡，改展示块 blur 提交落 XML", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 1 });
    const modelers: Modeler[] = [];

    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();

    const modeler = modelers[0];
    const shape = modeler?.get<{ get(id: string): unknown }>("elementRegistry", true).get("start");
    modeler?.get<{ select(element: unknown): void }>("selection", true).select(shape);

    // start 节点：表单绑定卡在、办理人/操作卡不挂
    const formKeyInput = await screen.findByRole("textbox", { name: "表单键 formKey" });
    expect((formKeyInput as HTMLInputElement).value).toBe("seed-approval-sheet");
    expect(screen.queryByRole("textbox", { name: "固定人员（CSV）" })).toBeNull();

    const blocksInput = screen.getByRole("textbox", { name: "展示块（CSV）" });
    fireEvent.change(blocksInput, { target: { value: "apply-info,extra-block" } });
    fireEvent.blur(blocksInput);

    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    expect(savedInput(saveDraft).bpmnXml).toContain('blocks="apply-info,extra-block"');
  });

  it("externalProperties：内置属性轨不渲染，会话态上抛（就绪 → 选中 → 取消 → 卸载复位）", async () => {
    const { api } = createApi();
    const sessions: FlowCanvasSession[] = [];
    const modelers: Modeler[] = [];

    const view = mount({
      api,
      externalProperties: true,
      onModelerReady: (m) => modelers.push(m),
      onSessionChange: (session) => sessions.push(session),
    });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");
    // 就绪：建模器上抛、无选中；内置轨（基本属性 / 流程配置卡）不出
    expect(sessions).toEqual([{ modeler, selected: null }]);
    expect(screen.queryByText("基本属性")).toBeNull();
    expect(screen.queryByText("流程配置")).toBeNull();

    // 选中 userTask → 选中态上抛；内置属性卡不出（属性位归宿主）
    const shape = modeler.get<{ get(id: string): unknown }>("elementRegistry", true).get("approve");
    act(() => {
      modeler.get<{ select(element: unknown): void }>("selection", true).select(shape);
    });
    await waitFor(() => {
      expect(sessions.at(-1)?.selected?.id).toBe("approve");
    });
    expect(sessions.at(-1)?.selected?.businessObject.$type).toBe("bpmn:UserTask");
    expect(sessions.at(-1)?.modeler).toBe(modeler);
    expect(screen.queryByRole("textbox", { name: "固定人员（CSV）" })).toBeNull();

    // 取消选中 → selected 复位
    act(() => {
      modeler.get<{ select(element: unknown): void }>("selection", true).select(null);
    });
    await waitFor(() => {
      expect(sessions.at(-1)).toEqual({ modeler, selected: null });
    });

    // 卸载 → 会话全空复位（宿主持有的建模器引用随之失效，陈旧实例不外泄）
    view.unmount();
    expect(sessions.at(-1)).toEqual({ modeler: null, selected: null });
  });

  it("FlowNodeProperties（外置属性面板）：回显选中节点扩展，改固定办理人 blur 提交 → dirty + 保存 XML 保真", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 1 });
    const modelers: Modeler[] = [];

    const view = mount({ api, externalProperties: true, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");
    // 宿主形态：会话态里的图元（注册表元素）递给外置面板
    const shape = modeler
      .get<{ get(id: string): unknown }>("elementRegistry", true)
      .get("approve") as SelectedShape;
    render(<FlowNodeProperties modeler={modeler} element={shape} api={api} />);

    const fixedUsersInput = await screen.findByRole("textbox", { name: "固定人员（CSV）" });
    expect((fixedUsersInput as HTMLInputElement).value).toBe("demo-alice");
    fireEvent.change(fixedUsersInput, { target: { value: "demo-alice,demo-bob" } });
    fireEvent.blur(fixedUsersInput);
    // 写通道同源：commandStack.changed → 画布 dirty
    await waitFor(() => {
      expect(screen.getByText("有未保存改动")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    expect(savedInput(saveDraft).bpmnXml).toContain('fixedUsers="demo-alice,demo-bob"');

    view.unmount();
  });

  it("宿主保存后换新 draftXml prop 不重导：节点与选中态保持（装载串取挂载时值）", async () => {
    const { api } = createApi();
    const modelers: Modeler[] = [];

    const view = mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");
    const shape = modeler.get<{ get(id: string): unknown }>("elementRegistry", true).get("approve");
    act(() => {
      modeler.get<{ select(element: unknown): void }>("selection", true).select(shape);
    });
    await screen.findByRole("textbox", { name: "固定人员（CSV）" });

    // 重导探针：导入一起步即记一笔（bpmn-js import.parse.start）
    const imports: unknown[] = [];
    modeler.on("import.parse.start", () => imports.push(1));
    // 宿主失效重取后的新草稿串（内容已不含 approve 节点）——若重导则节点消失、选中态丢
    view.rerenderWith({
      api,
      draftXml: blankProcessXml("std-approval", "seed-approval-sheet"),
      draftVersionNo: 1,
    });
    await new Promise((resolve) => setTimeout(resolve, 100));
    expect(imports).toEqual([]);
    expect(
      modeler.get<{ get(id: string): unknown }>("elementRegistry", true).get("approve"),
    ).toBeTruthy();
    expect(screen.getByRole("textbox", { name: "固定人员（CSV）" })).toBeTruthy();
  });
});

/** 选中画布图元（selection 服务驱动 = 用户点选的同一条事件链） */
function selectElement(modeler: Modeler, id: string): void {
  const element = modeler.get<{ get(id: string): unknown }>("elementRegistry", true).get(id);
  act(() => {
    modeler.get<{ select(element: unknown): void }>("selection", true).select(element);
  });
}

/** businessObject 探针（default / conditionExpression 两处标准 BPMN 属性读回） */
function boOf(
  modeler: Modeler,
  id: string,
): { default?: { id?: string }; conditionExpression?: { body?: string } } {
  return modeler
    .get<{ get(id: string): { businessObject: Record<string, unknown> } }>("elementRegistry", true)
    .get(id).businessObject as {
    default?: { id?: string };
    conditionExpression?: { body?: string };
  };
}

describe("FlowCanvas 连线条件（bpmn:SequenceFlow@conditionExpression + 网关默认流）", () => {
  it("网关出边：条件与名称回显 → 非法形态行内拦截不落模型 → 合法改写落保存入参", async () => {
    const { api, saveDraft } = createApi();
    saveDraft.mockResolvedValue({ draftVersionNo: 1 });
    const modelers: Modeler[] = [];
    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");

    // 点连线名选中的是外部标签（flow_gw_approved_label）→ 面板归一到连线本体后回显同一份条件
    selectElement(modeler, "flow_gw_approved_label");
    const condition = (await screen.findByRole("textbox", {
      name: "条件表达式",
    })) as HTMLTextAreaElement;
    expect(condition.value).toBe("${task.votes[0] == 'APPROVE'}");
    expect((screen.getByRole("textbox", { name: "连线名称" }) as HTMLInputElement).value).toBe(
      "通过",
    );
    // 源是排他网关 → 默认分支档可用
    expect((screen.getByRole("radio", { name: "默认分支" }) as HTMLButtonElement).disabled).toBe(
      false,
    );

    // 非法形态（缺 ${ 包裹）→ 行内报错，blur 不落模型（dirty 不翻）
    fireEvent.change(condition, { target: { value: "task.votes[0] == 'REJECT'" } });
    fireEvent.blur(condition);
    expect(await screen.findByText(/条件需非空/)).toBeTruthy();
    expect(screen.getByText("无改动")).toBeTruthy();
    expect(boOf(modeler, "flow_gw_approved").conditionExpression?.body).toBe(
      "${task.votes[0] == 'APPROVE'}",
    );

    // 合法改写 → 报错消失 + dirty + 落盘（> 转义为 &gt;）
    fireEvent.change(condition, { target: { value: "${form.amount > 1000}" } });
    fireEvent.blur(condition);
    await waitFor(() => {
      expect(screen.getByText("有未保存改动")).toBeTruthy();
    });
    expect(screen.queryByText(/条件需非空/)).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(saveDraft).toHaveBeenCalledTimes(1);
    });
    const xml = savedInput(saveDraft).bpmnXml;
    expect(xml).toContain('xsi:type="bpmn:tFormalExpression">${form.amount &gt; 1000}');
    expect(xml).not.toContain("APPROVE");
  });

  it("条件提交后服务端 V4 dry-run：只取本连线的 V4 issue 内联显示（别的检查/别处元素不显示）", async () => {
    const { api, validate } = createApi();
    validate.mockResolvedValue({
      issues: [
        { checkId: "V1", level: "ERROR", fieldKey: "flow_gw_approved", message: "别的规则" },
        {
          checkId: "V4_CONDITION_SYNTAX",
          level: "ERROR",
          fieldKey: "flow_other",
          message: "别处的语法错",
        },
        {
          checkId: "V4_CONDITION_SYNTAX",
          level: "ERROR",
          fieldKey: "flow_gw_approved",
          message: "UEL 比较子集不接受括号",
        },
      ],
    });
    const modelers: Modeler[] = [];
    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");

    selectElement(modeler, "flow_gw_approved");
    const condition = await screen.findByRole("textbox", { name: "条件表达式" });
    fireEvent.change(condition, { target: { value: "${(form.amount > 1)}" } });
    fireEvent.blur(condition);

    await waitFor(() => {
      expect(screen.getByText("V4_CONDITION_SYNTAX：UEL 比较子集不接受括号")).toBeTruthy();
    });
    expect(screen.queryByText("别的规则")).toBeNull();
    expect(screen.queryByText("别处的语法错")).toBeNull();
    // dry-run 入参带画布当前态 XML（未保存编辑也送检）
    const input = validate.mock.calls.at(-1)?.[0];
    if (input === undefined) throw new Error("validate 未收到入参");
    expect(input.defKey).toBe("std-approval");
    expect(input.bpmnXml).toContain("${(form.amount &gt; 1)}");
  });

  it("形态切换：默认分支 ⇄ 条件分支（default 设/摘 + 默认边条件互斥摘除）", async () => {
    const { api } = createApi();
    const modelers: Modeler[] = [];
    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");

    // flow_gw_rejected 种子即网关默认流：分段停在「默认分支」，条件框停用（默认边不求值）
    selectElement(modeler, "flow_gw_rejected");
    const condition = (await screen.findByRole("textbox", {
      name: "条件表达式",
    })) as HTMLTextAreaElement;
    expect(condition.disabled).toBe(true);
    expect(screen.getByRole("radio", { name: "默认分支" }).getAttribute("aria-checked")).toBe(
      "true",
    );

    // 切回条件分支 → 网关 default 属性摘除（reference 属性写 null，序列化即不落该属性），条件框恢复可用
    fireEvent.click(screen.getByRole("radio", { name: "条件分支" }));
    expect(boOf(modeler, "gw").default).toBeNull();
    expect(
      (screen.getByRole("textbox", { name: "条件表达式" }) as HTMLTextAreaElement).disabled,
    ).toBe(false);

    // 「通过」边设为默认 → default 指向它，且该边条件被摘（不留死配置）
    selectElement(modeler, "flow_gw_approved");
    fireEvent.click(screen.getByRole("radio", { name: "默认分支" }));
    expect(boOf(modeler, "gw").default?.id).toBe("flow_gw_approved");
    expect(boOf(modeler, "flow_gw_approved").conditionExpression).toBeUndefined();
    // 撤销两步回到种子态（形态切换 = 两次 updateProperties，逐步可撤）
    act(() => {
      modeler.get<{ undo(): void }>("commandStack", true).undo();
    });
    expect(boOf(modeler, "flow_gw_approved").conditionExpression?.body).toBe(
      "${task.votes[0] == 'APPROVE'}",
    );
  });

  it("排他网关卡：出线按声明序 + 默认流与缺条件标记 + 定位连线改选", async () => {
    const { api } = createApi();
    const modelers: Modeler[] = [];
    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");

    selectElement(modeler, "gw");
    expect(await screen.findByText("网关出线概览（只读）")).toBeTruthy();
    // 声明序 = 引擎求值序：通过（第 3 条流）先于驳回（第 4 条流）
    expect(screen.getByText("求值序 1").textContent).toBe("求值序 1");
    expect(screen.getByText("求值序 2").textContent).toBe("求值序 2");
    expect(screen.getByText("${task.votes[0] == 'APPROVE'}")).toBeTruthy();
    expect(screen.getByText("默认")).toBeTruthy();
    // 驳回边是默认流 → 不标缺条件
    expect(screen.queryAllByText("缺条件")).toHaveLength(0);

    // 默认流摘掉后同一张卡改标缺条件（写面在连线卡，这里只是只读概览）
    selectElement(modeler, "flow_gw_rejected");
    fireEvent.click(screen.getByRole("radio", { name: "条件分支" }));
    selectElement(modeler, "gw");
    await waitFor(() => {
      expect(screen.getByText("缺条件")).toBeTruthy();
    });

    // 定位：概览行 → 选中对应出边
    selectElement(modeler, "gw");
    const locateButtons = screen.getAllByRole("button", { name: "定位连线" });
    const firstLocate = locateButtons[0];
    if (firstLocate === undefined) throw new Error("定位按钮未渲染");
    fireEvent.click(firstLocate);
    expect(
      modeler
        .get<{ get(): { id: string }[] }>("selection", true)
        .get()
        .map((element) => element.id),
    ).toEqual(["flow_gw_approved"]);
  });

  it("非排他网关出边：默认分支档停用 + 条件不参与路由提示（网关概览不外溢）", async () => {
    const { api } = createApi();
    const modelers: Modeler[] = [];
    mount({ api, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");

    selectElement(modeler, "flow_start_approve");
    expect(await screen.findByRole("textbox", { name: "条件表达式" })).toBeTruthy();
    expect((screen.getByRole("radio", { name: "默认分支" }) as HTMLButtonElement).disabled).toBe(
      true,
    );
    expect(screen.getByText(/本线源节点不是排他网关/)).toBeTruthy();
    expect(screen.queryByText("网关出线概览（只读）")).toBeNull();
  });
});
