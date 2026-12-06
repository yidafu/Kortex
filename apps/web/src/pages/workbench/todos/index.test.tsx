// 我的待办列表页测试（路由布局方案 M2——待办/已办分段进 URL（search.tab）、任务列集渲染、
// E2E 数据卫生过滤、行点击进任务处理页、加载失败横幅。
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { renderWithRouter } from "../../../test/render-with-router";
import { WorkbenchTodosPage } from "./index";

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

const TASK_TODO = {
  taskId: "t1",
  instanceId: "i1",
  businessKey: "WO-9",
  defKey: "std-approval",
  nodeKey: "approve",
  nodeName: "部门审批",
  assignee: null,
  state: "CREATED",
  createdAt: "2026-11-24T08:00:00Z",
  claimAt: null,
  completeAt: null,
  vote: null,
  businessTitle: "管网告警处置",
  businessDeptName: "运维一部",
  businessWoTypeCode: "60100",
  businessDeadlineAt: "2099-01-01T08:00:00Z",
};

const TASK_DONE = {
  ...TASK_TODO,
  taskId: "t2",
  assignee: "dev-user",
  state: "COMPLETED",
  completeAt: "2026-11-24T09:00:00Z",
  vote: "APPROVE",
};

const TASK_E2E = {
  ...TASK_TODO,
  taskId: "t3",
  businessKey: "e2e-flow-sla-1",
  businessTitle: "e2e 全链审批",
};

function mountTodos() {
  const stub = trackedStub();
  stub.on("GET", /\/api\/flow\/tasks\/todo\?/, () =>
    envelope({ items: [TASK_TODO, TASK_E2E], page: 1, size: 20, total: 2, totalPages: 1 }),
  );
  stub.on("GET", /\/api\/flow\/tasks\/done\?/, () =>
    envelope({ items: [TASK_DONE], page: 1, size: 20, total: 1, totalPages: 1 }),
  );
  return {
    stub,
    ...renderWithRouter({
      initialPath: "/workbench/todos",
      mounts: {
        "/workbench/todos": <WorkbenchTodosPage />,
        "/workbench/todos/$taskId": <div>TASK_STUB</div>,
      },
    }),
  };
}

beforeEach(async () => {
  await initLocale();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("我的待办列表页", () => {
  it("待办列集渲染：任务名 / 工单号 mono / 节点 / 到达时间 / 剩余时限 / 状态；E2E 行默认隐藏", async () => {
    mountTodos();
    await waitFor(() => expect(screen.getByText("部门审批")).toBeTruthy());
    expect(screen.getByText("WO-9")).toBeTruthy();
    expect(screen.getByText("2026-11-24 08:00")).toBeTruthy();
    expect(screen.getByText(/剩 /)).toBeTruthy();
    expect(screen.getByText("待签收")).toBeTruthy();
    expect(screen.queryByText("e2e-flow-sla-1")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "显示测试数据" }));
    await waitFor(() => expect(screen.getByText("e2e-flow-sla-1")).toBeTruthy());
  });

  it("已办分段：URL tab=done + done 端点 + 完成时间 / 结论列", async () => {
    const { router } = mountTodos();
    await waitFor(() => expect(screen.getByText("部门审批")).toBeTruthy());
    fireEvent.click(screen.getByRole("radio", { name: "已办" }));
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ tab: "done" });
    });
    // 已办列集：完成时间 + 结论列（状态列退役）
    await waitFor(() => expect(screen.getByText("2026-11-24 09:00")).toBeTruthy());
    expect(screen.getByText("通过")).toBeTruthy();
  });

  it("行点击 → /workbench/todos/$taskId", async () => {
    const { router } = mountTodos();
    await waitFor(() => expect(screen.getByText("部门审批")).toBeTruthy());
    fireEvent.click(screen.getByText("部门审批"));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/todos/t1");
    });
    expect(screen.getByText("TASK_STUB")).toBeTruthy();
  });

  it("关键词筛选进 URL（keyword 服务端参数）", async () => {
    const { stub, router } = mountTodos();
    await waitFor(() => expect(screen.getByText("部门审批")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("关键词"), { target: { value: "告警" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ keyword: "告警" });
    });
    await waitFor(() => {
      expect(stub.calls.some((call) => decodeURIComponent(call.url).includes("keyword=告警"))).toBe(
        true,
      );
    });
  });

  it("加载失败 → 错误横幅可重试", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/flow\/tasks\/todo\?/, () => ({
      status: 500,
      body: { code: 50001, message: "内部错误", data: null, traceId: "t" },
    }));
    renderWithRouter({
      initialPath: "/workbench/todos",
      mounts: { "/workbench/todos": <WorkbenchTodosPage /> },
    });
    expect(await screen.findByText(/任务列表加载失败/)).toBeTruthy();
    expect(screen.getByRole("button", { name: "重试" })).toBeTruthy();
  });
});
