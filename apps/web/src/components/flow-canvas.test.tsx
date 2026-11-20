// 流程画布面板组件测试（packages/bpmn mount 边界 + 数据链——stubFetch 只桩 fetch 层，
// bpmn-js 真实渲染由包内 jsdom 桩链承载；std-approval 往返 = 验收样本）。
// 覆盖：装载导入 → 编辑 dirty → 保存 PUT draft 端点体（XML 往返保真 + CAS 游标链）→
// 发布 POST publish 端点体 + 幂等键 → 发布校验 ERROR/40980 冲突降级 → 空白引导模板。
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch, type StubFetchHandle } from "@kortex/test-utils/stub-fetch";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { ToastHost } from "@kortex/ui";
// bpmn-js jsdom 桩（SVG 矩阵/bbox/elementFromPoint——包内 test-setup 同源；真实画布渲染链）
import "@kortex/bpmn/test-support";
import { STD_APPROVAL_XML, type Modeler } from "@kortex/bpmn";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { FlowCanvas } from "./flow-canvas";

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

function mount(props: Partial<Parameters<typeof FlowCanvas>[0]> = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      {/* toast = 模块态旁路 + ToastHost 渲染位（测试内独立挂载——toast.tsx 注） */}
      <ToastHost />
      <FlowCanvas
        formKey="seed-approval-sheet"
        defKey="std-approval"
        draftXml={STD_APPROVAL_XML}
        draftVersionNo={0}
        {...props}
      />
    </QueryClientProvider>,
  );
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

  it("无草稿（draftXml=null）装载引导空白模板：process id = defKey + isExecutable=true", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 1 }),
    );

    mount({ draftXml: null, draftVersionNo: null });
    await waitForCanvas();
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
  });
});
