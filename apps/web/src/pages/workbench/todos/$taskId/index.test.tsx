// 审批任务处理页测试（路由布局方案 M2——动作可用性矩阵〔认领/同意/驳回/转办/加签按状态机
// 禁用 + title 原因〕、请求体对照契约（complete vote/comment、transfer targetAssignee、
// add-sign assignees 数组）、操作成功失效并返回待办、任务不在列表窗口 → Empty + 返回钮。
// stubFetch 首登记优先——夹具走参数化而非同路径覆盖。
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { renderWithRouter } from "../../../../test/render-with-router";
import { clearToasts, ToastHost } from "@kortex/ui";
import { WorkbenchTodoDetailPage } from "./index";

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

type TaskFixture = Record<string, unknown>;

function baseTask(overrides?: TaskFixture): TaskFixture {
  return {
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
    ...overrides,
  };
}

function mountDetail(options?: {
  task?: TaskFixture;
  doneTask?: TaskFixture;
  onStub?: (stub: ReturnType<typeof stubFetch>) => void;
}) {
  const stub = trackedStub();
  const items = options?.task !== undefined ? [options.task] : [];
  stub.on("GET", /\/api\/flow\/tasks\/todo\?/, () =>
    envelope({ items, page: 1, size: 100, total: items.length, totalPages: 1 }),
  );
  const doneItems = options?.doneTask !== undefined ? [options.doneTask] : [];
  stub.on("GET", /\/api\/flow\/tasks\/done\?/, () =>
    envelope({ items: doneItems, page: 1, size: 100, total: doneItems.length, totalPages: 1 }),
  );
  options?.onStub?.(stub);
  return {
    stub,
    ...renderWithRouter({
      initialPath: "/workbench/todos/t1",
      mounts: {
        "/workbench/todos/$taskId": (
          <>
            <WorkbenchTodoDetailPage />
            <ToastHost />
          </>
        ),
        "/workbench/todos": <div>TODOS_STUB</div>,
        "/workbench/orders/$businessKey": <div>ORDER_STUB</div>,
      },
    }),
  };
}

beforeEach(async () => {
  await initLocale();
  localStorage.clear();
  clearToasts();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("审批任务处理页", () => {
  it("CREATED 待签收：任务信息卡 + 工单上下文 rail + 认领可用 / 办理组禁用给原因", async () => {
    mountDetail({ task: baseTask() });
    expect(await screen.findByText("部门审批（approve）")).toBeTruthy();
    expect(screen.getByText("管网告警处置")).toBeTruthy();
    expect(screen.getAllByText("WO-9").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("运维一部")).toBeTruthy();
    expect(screen.getByText("60100")).toBeTruthy();
    // 动作矩阵（状态机决定——禁用给 title 原因不隐藏）
    expect((screen.getByRole("button", { name: "认领" }) as HTMLButtonElement).disabled).toBe(
      false,
    );
    const approve = screen.getByRole("button", { name: "同意" }) as HTMLButtonElement;
    expect(approve.disabled).toBe(true);
    expect(approve.closest("span")?.title).toBe("请先认领任务");
    const reject = screen.getByRole("button", { name: "驳回" }) as HTMLButtonElement;
    expect(reject.disabled).toBe(true);
    expect(reject.closest("span")?.title).toBe("请先认领任务");
    expect((screen.getByRole("button", { name: "转办" }) as HTMLButtonElement).disabled).toBe(true);
    expect((screen.getByRole("button", { name: "加签" }) as HTMLButtonElement).disabled).toBe(true);
    // 关联工单深链（双路由挂载）
    fireEvent.click(screen.getByRole("button", { name: "查看工单" }));
    await waitFor(() => {
      expect(screen.getByText("ORDER_STUB")).toBeTruthy();
    });
  });

  it("CLAIMED 本人在办：驳回意见必填；APPROVE 提交体对照契约 + 成功失效返回待办 + 身份头", async () => {
    const { stub, router } = mountDetail({
      task: baseTask({ state: "CLAIMED", assignee: "dev-user" }),
      onStub: (stub) => {
        stub.on("POST", /\/api\/flow\/tasks\/t1\/complete$/, () =>
          envelope({ taskId: "t1", taskState: "COMPLETED", instanceState: "RUNNING" }),
        );
      },
    });
    await waitFor(() => {
      expect((screen.getByRole("button", { name: "同意" }) as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
    // 驳回意见必填（意见空 → 禁用 + 原因；终态/认领原因不在场时意见校验接管 title）
    const reject = screen.getByRole("button", { name: "驳回" }) as HTMLButtonElement;
    expect(reject.disabled).toBe(true);
    expect(reject.closest("span")?.title).toBe("驳回必须填写审批意见");
    fireEvent.change(screen.getByLabelText("审批意见"), { target: { value: "材料不足" } });
    await waitFor(() => expect(reject.disabled).toBe(false));
    fireEvent.click(screen.getByRole("button", { name: "同意" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/flow/tasks/t1/complete"),
      );
      expect(post?.body).toMatchObject({ vote: "APPROVE", comment: "材料不足" });
    });
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/todos");
    });
    expect(screen.getByText("TODOS_STUB")).toBeTruthy();
    // 身份头必携（任务面身份守卫载体）
    expect(
      stub.calls.find((call) => call.url.includes("/flow/tasks/t1/complete"))?.headers[
        "x-actor-id"
      ],
    ).toBe("dev-user");
  });

  it("REJECT 提交体：vote=REJECT + comment 必填值", async () => {
    const { stub } = mountDetail({
      task: baseTask({ state: "CLAIMED", assignee: "dev-user" }),
      onStub: (stub) => {
        stub.on("POST", /\/api\/flow\/tasks\/t1\/complete$/, () =>
          envelope({ taskId: "t1", taskState: "COMPLETED", instanceState: "RUNNING" }),
        );
      },
    });
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "驳回" }) as HTMLButtonElement).toBeTruthy();
    });
    fireEvent.change(screen.getByLabelText("审批意见"), {
      target: { value: "信息不齐，退回补充" },
    });
    fireEvent.click(screen.getByRole("button", { name: "驳回" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/flow/tasks/t1/complete"),
      );
      expect(post?.body).toMatchObject({ vote: "REJECT", comment: "信息不齐，退回补充" });
    });
  });

  it("认领 → POST claim（无请求体）+ 成功失效返回待办", async () => {
    const { stub } = mountDetail({
      task: baseTask(),
      onStub: (stub) => {
        stub.on("POST", /\/api\/flow\/tasks\/t1\/claim$/, () =>
          envelope({ taskId: "t1", state: "CLAIMED", assignee: "dev-user" }),
        );
      },
    });
    await waitFor(() => {
      expect((screen.getByRole("button", { name: "认领" }) as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
    fireEvent.click(screen.getByRole("button", { name: "认领" }));
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "POST" && call.url.includes("/flow/tasks/t1/claim"),
        ),
      ).toBe(true);
    });
    // settle = 失效列表 + 返回待办（toast 随路由卸载——断言导航落点）
    await waitFor(() => {
      expect(screen.getByText("TODOS_STUB")).toBeTruthy();
    });
  });

  it("转办弹框：targetAssignee 请求体对照契约", async () => {
    const { stub } = mountDetail({
      task: baseTask({ state: "CLAIMED", assignee: "dev-user" }),
      onStub: (stub) => {
        stub.on("POST", /\/api\/flow\/tasks\/t1\/transfer$/, () =>
          envelope({ taskId: "t1", state: "CLAIMED", assignee: "wang-wei" }),
        );
      },
    });
    await waitFor(() => {
      expect((screen.getByRole("button", { name: "转办" }) as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
    fireEvent.click(screen.getByRole("button", { name: "转办" }));
    await waitFor(() => expect(screen.getByText("转办任务")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("转办给（人员键）"), { target: { value: "wang-wei" } });
    // 弹框确认钮与行操作钮同名（Radix modal 打开时背景 aria-hidden——getByRole 只见弹框内按钮，
    // .at(-1) 于开/闭两态均落弹框确认位）
    const confirm = screen.getAllByRole("button", { name: "转办" }).at(-1) as HTMLButtonElement;
    fireEvent.click(confirm);
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "POST" && call.url.includes("/flow/tasks/t1/transfer"),
        ),
      ).toBe(true);
    });
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/flow/tasks/t1/transfer"),
      );
      expect(post?.body).toMatchObject({ targetAssignee: "wang-wei" });
    });
  });

  it("加签弹框：assignees 数组 + type/mode 请求体对照契约", async () => {
    const { stub } = mountDetail({
      task: baseTask({ state: "CLAIMED", assignee: "dev-user" }),
      onStub: (stub) => {
        stub.on("POST", /\/api\/flow\/tasks\/t1\/add-sign$/, () =>
          envelope({ taskId: "t1", state: "CLAIMED" }),
        );
      },
    });
    await waitFor(() => {
      expect((screen.getByRole("button", { name: "加签" }) as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
    fireEvent.click(screen.getByRole("button", { name: "加签" }));
    await waitFor(() => expect(screen.getByLabelText("加签人（逗号分隔人员键）")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("加签人（逗号分隔人员键）"), {
      target: { value: "zhang-san, li-si" },
    });
    const confirm = screen.getAllByRole("button", { name: "加签" }).at(-1) as HTMLButtonElement;
    fireEvent.click(confirm);
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/flow/tasks/t1/add-sign"),
      );
      expect(post?.body).toMatchObject({
        type: "BACK",
        mode: "SERIAL",
        assignees: ["zhang-san", "li-si"],
      });
    });
  });

  it("终态（已办 COMPLETED）：办理组隐藏、任务信息只读", async () => {
    mountDetail({
      doneTask: baseTask({ state: "COMPLETED", assignee: "dev-user", vote: "APPROVE" }),
    });
    await waitFor(() => expect(screen.getByText("部门审批（approve）")).toBeTruthy());
    expect(screen.queryByRole("button", { name: "认领" })).toBeNull();
    expect(screen.queryByRole("button", { name: "同意" })).toBeNull();
    expect(screen.queryByLabelText("审批意见")).toBeNull();
  });

  it("任务不在两列表窗口 → 空态 + 返回待办列表钮", async () => {
    const { router } = mountDetail();
    expect(await screen.findByText(/任务不在当前待办 \/ 已办列表中/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "返回待办列表" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/todos");
    });
    expect(screen.getByText("TODOS_STUB")).toBeTruthy();
  });

  it("操作失败（409 已被他签收）→ toast 错误不导航", async () => {
    const { router } = mountDetail({
      task: baseTask(),
      onStub: (stub) => {
        stub.on("POST", /\/api\/flow\/tasks\/t1\/claim$/, () => ({
          status: 409,
          body: { code: 40905, message: "已被他人认领", data: null, traceId: "t" },
        }));
      },
    });
    await waitFor(() => expect(screen.getByRole("button", { name: "认领" })).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "认领" }));
    await waitFor(() => {
      expect(screen.getByText(/操作失败/)).toBeTruthy();
    });
    expect(router.state.location.pathname).toBe("/workbench/todos/t1");
  });
});
