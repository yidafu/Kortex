// 按节点预览独立页测试（§11.5 侧板拆页——renderWithRouter 真路由 + stubFetch 只桩 fetch 层）。
// 覆盖：默认 START 视图请求不带 nodeKey / 切任务节点后请求带 nodeKey / 三节主体渲染
// （可见块 Tag 列 + 可编辑块 KeyCap 列 + 样例数据 JSON mono 块）/ preview 501 → pvEmpty 空态。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../test/render-with-router";
import { FlowFormNodePreviewPage } from "./preview-page";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const detail = {
  summary: {
    formKey: "device-change",
    name: "设备异动申请",
    woTypeCode: "010204",
    processDefKey: "device-apply-flow",
    status: "DRAFT",
    latestReleaseVersion: null,
    updatedAt: "2026-11-14T10:00:00Z",
  },
  tableGroup: { tables: [], versionNo: 0 },
  blocks: [
    { blockKey: "basic", title: "基本信息", sortNo: 0 },
    { blockKey: "detail", title: "明细", sortNo: 1 },
  ],
  processDraft: "<bpmn/>",
  processDraftVersionNo: 3,
  nodeBindings: [
    { nodeKey: "start", nodeName: "开始", nodeType: "startEvent", blocks: [] },
    { nodeKey: "task-apply", nodeName: "填写申请", nodeType: "userTask", blocks: [] },
    { nodeKey: "task-review", nodeName: "审核", nodeType: "userTask", blocks: [] },
  ],
  nodeDispatchers: [],
  readiness: [
    { step: "1", ready: true, reason: "" },
    { step: "2", ready: false, reason: "步骤2未就绪" },
    { step: "3", ready: false, reason: "" },
    { step: "4", ready: false, reason: "" },
    { step: "5", ready: false, reason: "" },
    { step: "6", ready: false, reason: "" },
    { step: "7", ready: false, reason: "" },
  ],
};

const previewView = {
  formKey: "device-change",
  nodeKey: null,
  viewMode: "START",
  visibleBlocks: [{ blockKey: "basic", title: "基本信息", sortNo: 0 }],
  editableBlockKeys: ["detail"],
  schema: null,
  sampleData: { business_key: "WO-2026-0001" },
};

let stub: ReturnType<typeof stubFetch>;

function mountPreviewPage() {
  stub.on("GET", /\/api\/flow-forms\/device-change\/preview/, () => envelope(previewView));
  stub.on("GET", /\/api\/flow-forms\/device-change$/, () => envelope(detail));
  return renderWithRouter({
    initialPath: "/design/flow-forms/device-change/preview",
    mounts: { "/design/flow-forms/$formKey/preview": <FlowFormNodePreviewPage /> },
  });
}

const previewCalls = () =>
  stub.calls.filter((c) => c.method === "GET" && c.url.includes("/device-change/preview"));

describe("按节点预览独立页", () => {
  afterEach(() => {
    stub.restore();
  });

  it("默认 START 视图：请求不带 nodeKey，页头（名称/formKey/状态/页题）与三节主体渲染", async () => {
    await initLocale();
    stub = stubFetch();
    mountPreviewPage();
    // 页头聚合详情到位（名称 + formKey + 状态）
    await waitFor(() => {
      expect(screen.getByText("设备异动申请")).toBeTruthy();
    });
    expect(screen.getByText("device-change")).toBeTruthy();
    expect(screen.getByText("DRAFT")).toBeTruthy();
    // 三节主体：可见块（Tag）/ 可编辑块（KeyCap）/ 样例数据（JSON mono）
    await waitFor(() => {
      expect(screen.getByText("基本信息")).toBeTruthy();
    });
    expect(screen.getByText("detail")).toBeTruthy();
    expect(screen.getByText(/WO-2026-0001/)).toBeTruthy();
    // 默认视图请求：viewMode=START 且不带 nodeKey（api.ts query 序列化跳过 undefined）
    const calls = previewCalls();
    expect(calls.length).toBeGreaterThan(0);
    expect(calls[0]!.url).toContain("viewMode=START");
    expect(calls[0]!.url).not.toContain("nodeKey=");
  });

  it("切换任务节点：请求携带 nodeKey=task-apply&viewMode=TASK；切历史回 HISTORY", async () => {
    await initLocale();
    stub = stubFetch();
    mountPreviewPage();
    await waitFor(() => {
      expect(previewCalls().length).toBeGreaterThan(0);
    });
    const select = screen.getByLabelText("按节点预览") as HTMLSelectElement;
    fireEvent.change(select, { target: { value: "task-apply" } });
    await waitFor(() => {
      expect(
        previewCalls().some(
          (c) => c.url.includes("nodeKey=task-apply") && c.url.includes("viewMode=TASK"),
        ),
      ).toBe(true);
    });
    fireEvent.change(select, { target: { value: "__history" } });
    await waitFor(() => {
      expect(previewCalls().some((c) => c.url.includes("viewMode=HISTORY"))).toBe(true);
    });
  });

  it("preview 501 占位（code 50101）→ pvEmpty 空态文案", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/flow-forms\/device-change\/preview/, () => ({
      status: 501,
      body: { code: 50101, message: "not implemented", traceId: "t" },
    }));
    stub.on("GET", /\/api\/flow-forms\/device-change$/, () => envelope(detail));
    renderWithRouter({
      initialPath: "/design/flow-forms/device-change/preview",
      mounts: { "/design/flow-forms/$formKey/preview": <FlowFormNodePreviewPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("预览接口随 R15-3/5 批解锁——面板壳先落")).toBeTruthy();
    });
  });
});
