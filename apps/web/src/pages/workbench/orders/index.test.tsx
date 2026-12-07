// 工单列表页测试（路由布局方案 M2——谓词页签参数下推（MINE→handlerActor / INITIATED→startedBy
// / OVERDUE→deadlineFilter）、筛选进 URL、E2E 数据卫生过滤、空态二分（无数据 vs 筛选无结果）、
// 行点击进详情、分页交互。
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { renderWithRouter } from "../../../test/render-with-router";
import { WorkbenchOrdersListPage } from "./index";

const activeStubs: Array<ReturnType<typeof stubFetch>> = [];

function trackedStub(): ReturnType<typeof stubFetch> {
  const stub = stubFetch();
  activeStubs.push(stub);
  return stub;
}

afterEach(() => {
  activeStubs.splice(0).forEach((stub) => stub.restore());
});

const envelope = (data: unknown, status = 200) => ({
  status,
  body: { code: 0, message: "OK", data, traceId: "t" },
});

const ROW_A = {
  businessKey: "WO-2026-1",
  formKey: "w1",
  woTypeCode: "60100",
  title: "管网告警处置",
  status: "PROCESSING",
  priority: "HIGH",
  handlerActor: "u9",
  handlerName: "王九",
  deadlineAt: "2026-11-25T08:30:00Z",
  startedAt: "2026-11-24T08:30:00Z",
  deadlineMark: "URGED",
};

const ROW_E2E = {
  businessKey: "e2e-nr-1795264380381",
  formKey: "w1",
  title: "e2e 渲染表单",
  status: "CLOSED",
  startedAt: "2026-11-24T01:00:00Z",
};

function rowsPage(items: unknown[], total = items.length) {
  return { items, total };
}

function mountList(props?: { detailStub?: boolean }) {
  const stub = trackedStub();
  stub.on("GET", /\/api\/form-data\?/, () => envelope(rowsPage([ROW_A, ROW_E2E])));
  const mounts: Record<string, React.ReactNode> = {
    "/workbench/orders": <WorkbenchOrdersListPage />,
  };
  if (props?.detailStub !== false) {
    mounts["/workbench/orders/$businessKey"] = <div>DETAIL_STUB</div>;
  }
  return { stub, ...renderWithRouter({ initialPath: "/workbench/orders", mounts }) };
}

beforeEach(async () => {
  await initLocale();
  localStorage.clear();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("工单列表页", () => {
  it("列表呈现：列集 / 状态中文 Tag / mark 徽标（URGED warning）/ E2E 行默认隐藏", async () => {
    mountList();
    await waitFor(() => expect(screen.getByText("管网告警处置")).toBeTruthy());
    expect(screen.getByText("WO-2026-1")).toBeTruthy();
    // 状态词与筛选下拉 option 同文——getAll 断言
    expect(screen.getAllByText("处理中").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("王九")).toBeTruthy();
    expect(screen.getByText("已催办")).toBeTruthy();
    // E2E 命名空间默认隐藏
    expect(screen.queryByText("e2e-nr-1795264380381")).toBeNull();
    // 页头主操作 + 描述统计
    expect(screen.getByRole("button", { name: "发起工单" })).toBeTruthy();
    expect(screen.getByText(/共 2 单/)).toBeTruthy();
    // 切显示测试数据后 E2E 行可见
    fireEvent.click(screen.getByRole("button", { name: "显示测试数据" }));
    await waitFor(() => expect(screen.getByText("e2e-nr-1795264380381")).toBeTruthy());
  });

  it("行点击 → /workbench/orders/$businessKey", async () => {
    const { router } = mountList();
    await waitFor(() => expect(screen.getByText("管网告警处置")).toBeTruthy());
    fireEvent.click(screen.getByText("管网告警处置"));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/WO-2026-1");
    });
    expect(screen.getByText("DETAIL_STUB")).toBeTruthy();
  });

  it("谓词页签参数下推：MINE→handlerActor / HANDLED→scope / INITIATED→startedBy=mine / OVERDUE→deadlineFilter", async () => {
    const { stub, router } = mountList({ detailStub: false });
    await waitFor(() => expect(screen.getByText("管网告警处置")).toBeTruthy());
    const listCalls = () => stub.calls.filter((call) => call.url.includes("/api/form-data?"));
    const before = listCalls().length;

    fireEvent.click(screen.getByRole("tab", { name: "待我处理" }));
    await waitFor(() => {
      expect(listCalls().some((call) => call.url.includes("handlerActor=dev-user"))).toBe(true);
    });
    expect(router.state.location.search).toMatchObject({ predicate: "MINE" });

    fireEvent.click(screen.getByRole("tab", { name: "我经手" }));
    await waitFor(() => {
      expect(listCalls().some((call) => call.url.includes("scope=HANDLED"))).toBe(true);
    });
    expect(router.state.location.search).toMatchObject({ predicate: "HANDLED" });

    fireEvent.click(screen.getByRole("tab", { name: "我发起" }));
    await waitFor(() => {
      expect(listCalls().some((call) => call.url.includes("startedBy=mine"))).toBe(true);
    });
    expect(router.state.location.search).toMatchObject({ predicate: "INITIATED" });

    fireEvent.click(screen.getByRole("tab", { name: "超期" }));
    await waitFor(() => {
      expect(listCalls().some((call) => call.url.includes("deadlineFilter=OVERDUE"))).toBe(true);
    });
    expect(router.state.location.search).toMatchObject({ predicate: "OVERDUE" });
    // 谓词切换重置页码（每次都从 page=1 起）
    for (const call of listCalls().slice(before)) {
      expect(call.url).toMatch(/[?&]page=1/);
    }
  });

  it("筛选进 URL：关键词查询触发 keyword 参数；重置清空", async () => {
    const { stub } = mountList({ detailStub: false });
    await waitFor(() => expect(screen.getByText("管网告警处置")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("关键词"), { target: { value: "管网" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) =>
            call.url.includes("keyword=") && decodeURIComponent(call.url).includes("keyword=管网"),
        ),
      ).toBe(true);
    });
    fireEvent.click(screen.getByRole("button", { name: "重置" }));
    await waitFor(() => {
      const listCalls = stub.calls.filter((call) => call.url.includes("/api/form-data?"));
      const last = listCalls[listCalls.length - 1];
      expect(last?.url.includes("keyword=")).toBe(false);
    });
  });

  it("空态二分：无筛选 = 引导发起；筛选无结果 = 清空筛选动作", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\?/, () => envelope(rowsPage([])));
    renderWithRouter({
      initialPath: "/workbench/orders",
      mounts: { "/workbench/orders": <WorkbenchOrdersListPage /> },
    });
    expect(await screen.findByText("暂无工单——点击「发起工单」开始")).toBeTruthy();
    expect(screen.getAllByRole("button", { name: "发起工单" }).length).toBeGreaterThanOrEqual(1);

    // 筛选无结果 → 空态给清空筛选
    fireEvent.change(screen.getByLabelText("关键词"), { target: { value: "不存在" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => expect(screen.getByText("无符合条件的工单")).toBeTruthy());
    expect(screen.getByRole("button", { name: "清空筛选" })).toBeTruthy();
  });

  it("列表加载失败 → 错误横幅可重试", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\?/, () => ({
      status: 500,
      body: { code: 50001, message: "内部错误", data: null, traceId: "t" },
    }));
    renderWithRouter({
      initialPath: "/workbench/orders",
      mounts: { "/workbench/orders": <WorkbenchOrdersListPage /> },
    });
    expect(await screen.findByText(/工单列表加载失败/)).toBeTruthy();
    expect(screen.getByRole("button", { name: "重试" })).toBeTruthy();
  });

  it("分页交互：下一页 / 改条数写 URL（page/size 进 search）", async () => {
    const items = Array.from({ length: 20 }, (_, i) => ({
      ...ROW_A,
      businessKey: `WO-${i + 1}`,
    }));
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\?/, () => envelope(rowsPage(items, 45)));
    const { router } = renderWithRouter({
      initialPath: "/workbench/orders",
      mounts: { "/workbench/orders": <WorkbenchOrdersListPage /> },
    });
    await waitFor(() => expect(screen.getByText(/共 45 条/)).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ page: 2, size: 20 });
    });
    fireEvent.change(screen.getByLabelText("每页条数"), { target: { value: "50" } });
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ page: 1, size: 50 });
    });
    await waitFor(() => {
      expect(stub.calls.some((call) => /[?&]page=1&size=50/.test(call.url))).toBe(true);
    });
  });
});
