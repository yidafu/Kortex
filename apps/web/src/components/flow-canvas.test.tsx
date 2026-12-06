// 流程画布面板组件测试（packages/bpmn mount 边界 + 数据链——stubFetch 只桩 fetch 层，
// bpmn-js 真实渲染由包内 jsdom 桩链承载；std-approval 往返 = 验收样本）。
// 覆盖：装载导入 → 编辑 dirty → 保存 PUT draft 端点体（XML 往返保真 + CAS 游标链）→
// 发布 POST publish 端点体 + 幂等键 → 发布校验 ERROR/40980 冲突降级 → 空白引导模板。
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch, type StubFetchHandle } from "@kortex/test-utils/stub-fetch";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ToastHost } from "@kortex/ui";
// bpmn-js jsdom 桩（SVG 矩阵/bbox/elementFromPoint——包内 test-setup 同源；真实画布渲染链）
import "@kortex/bpmn/test-support";
import { blankProcessXml, STD_APPROVAL_XML, type Modeler } from "@kortex/bpmn";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import {
  FlowCanvas,
  FlowNodeProperties,
  type FlowCanvasSession,
  type SelectedShape,
} from "./flow-canvas";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});
const conflict = (code: number) => ({
  status: 409,
  body: { code, message: "conflict", traceId: "t" },
});

let stub: StubFetchHandle;

beforeAll(async () => {
  await initLocale();
});

afterEach(() => {
  stub.restore();
  vi.restoreAllMocks();
});

type CanvasProps = Partial<Parameters<typeof FlowCanvas>[0]>;

function mount(props: CanvasProps = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const tree = (next: CanvasProps) => (
    <QueryClientProvider client={client}>
      {/* toast = 模块态旁路 + ToastHost 渲染位（测试内独立挂载——toast.tsx 注） */}
      <ToastHost />
      <FlowCanvas
        formKey="seed-approval-sheet"
        defKey="std-approval"
        draftXml={STD_APPROVAL_XML}
        draftVersionNo={0}
        {...next}
      />
    </QueryClientProvider>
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

describe("FlowCanvas（流程画布面板——数据链）", () => {
  it("std-approval 往返：装载种子 XML → 保存 → PUT draft 端点体含 kortex 扩展族与首存 CAS 游标 0", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 1 }),
    );

    mount();
    await waitForCanvas();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));

    await waitFor(() => {
      const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
      expect(put).toBeTruthy();
    });
    const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
    if (put === undefined) throw new Error("PUT draft 未发出");
    const body = put.body as { bpmnXml: string; draftVersionNo: number };
    // 端点体断言：XML 往返保真（std-approval 种子扩展族全在）+ 首存 CAS 游标 0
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
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 5 }),
    );
    const modelers: Modeler[] = [];

    mount({ draftVersionNo: 3, onModelerReady: (m) => modelers.push(m) });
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
      const puts = stub.calls.filter((c) => c.method === "PUT" && c.url.includes("/draft"));
      expect(puts.length).toBe(1);
    });
    const first = stub.calls.filter((c) => c.method === "PUT" && c.url.includes("/draft"))[0];
    if (first === undefined) throw new Error("首次 PUT draft 未发出");
    expect((first.body as { draftVersionNo: number }).draftVersionNo).toBe(3);

    // 连续保存：本会话游标自链（5 → 不等父刷新）
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      const puts = stub.calls.filter((c) => c.method === "PUT" && c.url.includes("/draft"));
      expect(puts.length).toBe(2);
    });
    const second = stub.calls.filter((c) => c.method === "PUT" && c.url.includes("/draft"))[1];
    if (second === undefined) throw new Error("二次 PUT draft 未发出");
    expect((second.body as { draftVersionNo: number }).draftVersionNo).toBe(5);
    // 连续保存两条 toast 在 3.5s 窗口内并存（getAllByText）
    await waitFor(() => {
      expect(screen.getAllByText("草稿已保存（v5）").length).toBeGreaterThan(0);
    });
  });

  it("发布：POST publish 端点体直携 bpmnXml + Idempotency-Key；published=true 出版本 toast", async () => {
    stub = stubFetch();
    stub.on("POST", /\/api\/process-definitions\/std-approval\/publish$/, () =>
      envelope({ published: true, version: 1, issues: [], irHash: "h", firstPublish: true }),
    );

    mount();
    await waitForCanvas();
    fireEvent.click(screen.getByRole("button", { name: "发布" }));

    await waitFor(() => {
      const post = stub.calls.find((c) => c.method === "POST" && c.url.includes("/publish"));
      expect(post).toBeTruthy();
    });
    const post = stub.calls.find((c) => c.method === "POST" && c.url.includes("/publish"));
    if (post === undefined) throw new Error("POST publish 未发出");
    expect((post.body as { bpmnXml: string }).bpmnXml).toContain('formKey="seed-approval-sheet"');
    expect(post.headers["idempotency-key"]).toBeTruthy();
    await waitFor(() => {
      expect(screen.getByText("已发布 v1")).toBeTruthy();
    });
  });

  it("发布校验 ERROR（published:false）→ 阻断 toast 随首个 issue；40980 CAS 冲突出刷新提示", async () => {
    stub = stubFetch();
    stub.on("POST", /\/api\/process-definitions\/std-approval\/publish$/, () =>
      envelope({
        published: false,
        version: null,
        issues: [
          { checkId: "V2", level: "ERROR", fieldKey: "start", message: "发起节点未绑发起表单" },
          { checkId: "V5", level: "WARN", fieldKey: null, message: "warn-only" },
        ],
      }),
    );
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () => conflict(40980));

    mount();
    await waitForCanvas();

    fireEvent.click(screen.getByRole("button", { name: "发布" }));
    await waitFor(() => {
      expect(screen.getByText(/发布校验未通过/)).toBeTruthy();
    });
    expect(screen.getByText(/发起节点未绑发起表单/)).toBeTruthy();

    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));
    await waitFor(() => {
      expect(screen.getByText(/草稿已被他处修改/)).toBeTruthy();
    });
  });

  it("无草稿（draftXml=null）装载引导空白模板：process id = defKey + isExecutable=true + formKey 预绑发起节点", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 1 }),
    );

    mount({ draftXml: null, draftVersionNo: null });
    await waitForCanvas();
    // 无选中态：属性轨空态提示
    expect(
      screen.getByText("选中画布节点后在此编辑属性（表单绑定 / 办理人 / 操作开关）"),
    ).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "保存草稿" }));

    await waitFor(() => {
      const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
      expect(put).toBeTruthy();
    });
    const draftPut = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
    if (draftPut === undefined) throw new Error("PUT draft 未发出");
    const xml = (draftPut.body as { bpmnXml: string }).bpmnXml;
    expect(xml).toContain('<bpmn:process id="std-approval" isExecutable="true">');
    expect(xml).toContain('<bpmn:startEvent id="StartEvent_1"');
    // V2_START_BINDING 首关：引导模板预绑发起表单（blankProcessXml formKey 形参）
    expect(xml).toContain('<kortex:formBinding formKey="seed-approval-sheet" />');
  });

  it("属性轨：选中 userTask 回显 kortex 扩展，改固定办理人 + 开驳回开关 → 保存 XML 保真", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 1 }),
    );
    const modelers: Modeler[] = [];

    mount({ onModelerReady: (m) => modelers.push(m) });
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
      const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
      expect(put).toBeTruthy();
    });
    const draftPut = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
    if (draftPut === undefined) throw new Error("PUT draft 未发出");
    const xml = (draftPut.body as { bpmnXml: string }).bpmnXml;
    expect(xml).toContain('fixedUsers="demo-alice,demo-bob"');
    expect(xml).toContain('rejectEnabled="true"');
    expect(xml).not.toContain('rejectEnabled="false"');
  });

  it("属性轨：选中 start 节点只挂表单绑定卡，改展示块 blur 提交落 XML", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 1 }),
    );
    const modelers: Modeler[] = [];

    mount({ onModelerReady: (m) => modelers.push(m) });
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
      const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
      expect(put).toBeTruthy();
    });
    const draftPut = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
    if (draftPut === undefined) throw new Error("PUT draft 未发出");
    const xml = (draftPut.body as { bpmnXml: string }).bpmnXml;
    expect(xml).toContain('blocks="apply-info,extra-block"');
  });

  it("externalProperties：内置属性轨不渲染，会话态上抛（就绪 → 选中 → 取消 → 卸载复位）", async () => {
    stub = stubFetch();
    const sessions: FlowCanvasSession[] = [];
    const modelers: Modeler[] = [];

    const view = mount({
      externalProperties: true,
      onModelerReady: (m) => modelers.push(m),
      onSessionChange: (session) => sessions.push(session),
    });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");
    // 就绪：建模器上抛、无选中；内置轨（含空态提示）不出
    expect(sessions).toEqual([{ modeler, selected: null }]);
    expect(
      screen.queryByText("选中画布节点后在此编辑属性（表单绑定 / 办理人 / 操作开关）"),
    ).toBeNull();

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
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 1 }),
    );
    const modelers: Modeler[] = [];
    mount({ externalProperties: true, onModelerReady: (m) => modelers.push(m) });
    await waitForCanvas();
    const modeler = modelers[0];
    if (modeler === undefined) throw new Error("建模器未就绪");
    // 宿主形态：会话态里的图元（注册表元素）递给外置面板
    const shape = modeler
      .get<{ get(id: string): unknown }>("elementRegistry", true)
      .get("approve") as SelectedShape;
    render(<FlowNodeProperties modeler={modeler} element={shape} />);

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
      expect(stub.calls.some((c) => c.method === "PUT" && c.url.includes("/draft"))).toBe(true);
    });
    const draftPut = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/draft"));
    if (draftPut === undefined) throw new Error("PUT draft 未发出");
    expect((draftPut.body as { bpmnXml: string }).bpmnXml).toContain(
      'fixedUsers="demo-alice,demo-bob"',
    );
  });

  it("宿主保存后换新 draftXml prop 不重导：节点与选中态保持（装载串取挂载时值）", async () => {
    stub = stubFetch();
    const modelers: Modeler[] = [];
    const view = mount({ onModelerReady: (m) => modelers.push(m) });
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
