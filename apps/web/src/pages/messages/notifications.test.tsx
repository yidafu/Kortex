import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { isSafeInternalPath, resolveJumpTarget, type JumpRoute } from "./jump";
import { NotificationCenterPage } from "./index";
import { ensureMessagesStrings } from "./strings";

// 通知中心测试（/messages——todo-list 任务 9b 测试要点③深链解析 + 已读幂等 + 角标数据源）。
// 覆盖：summary 栏（分类汇总）、未读行渲染、深链解析纯函数全分支（DETAIL/TODO/START/降级/
// sourceLink 安全域）、点击跳转时序（jump-target → 已读幂等 → navigate）、jump-target 40406
// 降级不崩、全部已读/批量已读回显。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const notification = (overrides: Record<string, unknown> = {}) => ({
  id: 1,
  recipientId: "dev-user",
  title: "工单已超期",
  content: "SBWX20261118001 已超期 30 分钟",
  eventType: "workorder.overdue",
  businessKey: "SBWX20261118001",
  targetType: "DETAIL",
  taskId: null,
  sourceLink: null,
  readStatus: "UNREAD",
  readAt: null,
  createTime: "2026-11-18T23:00:00Z",
  ...overrides,
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return (
    <>
      <ToastHost />
      {node}
    </>
  );
}

/** 首个「查看详情」按钮（rows 文档序 = 未读行 id 1 优先；noUncheckedIndexedAccess 非空收窄） */
function firstOpenButton(): HTMLElement {
  const first = screen.getAllByRole("button", { name: "查看详情" })[0];
  if (first === undefined) throw new Error("open button not found");
  return first;
}

beforeEach(async () => {
  await initLocale();
  ensureMessagesStrings();
  clearToasts();
  stub = stubFetch();
  stub.on("GET", /\/api\/notifications\/summary$/, () =>
    envelope({
      total: 3,
      unread: 2,
      groups: [{ eventType: "workorder.overdue", total: 3, unread: 2 }],
    }),
  );
  stub.on("GET", /\/api\/notifications(\?|$)/, () =>
    envelope({
      items: [
        notification(),
        notification({
          id: 2,
          title: "工单已办结",
          content: "SBWX20261118002 已办结",
          businessKey: "SBWX20261118002",
          readStatus: "READ",
          readAt: "2026-11-18T23:10:00Z",
        }),
      ],
      total: 2,
    }),
  );
});

afterEach(() => {
  stub.restore();
  clearToasts();
});

describe("深链解析纯函数（jump.ts）", () => {
  it("DETAIL + businessKey → 工单详情（WB5 已落位路由）", () => {
    expect(
      resolveJumpTarget({
        targetType: "DETAIL",
        businessKey: "SBWX001",
        taskId: null,
        sourceLink: null,
      }),
    ).toEqual({
      kind: "order-detail",
      businessKey: "SBWX001",
    });
  });

  it("TODO + businessKey → 工单详情（任务段锚随任务面批）", () => {
    expect(
      resolveJumpTarget({
        targetType: "TODO",
        businessKey: "SBWX001",
        taskId: "t-9",
        sourceLink: null,
      }),
    ).toEqual({
      kind: "order-detail",
      businessKey: "SBWX001",
    });
  });

  it("TODO 无 businessKey → 降级不跳（taskId 透出）", () => {
    const route = resolveJumpTarget({
      targetType: "TODO",
      businessKey: null,
      taskId: "t-9",
      sourceLink: null,
    });
    expect(route).toEqual({ kind: "invalid", reason: "jumpTodoNoBusiness", taskId: "t-9" });
  });

  it("START → 发起面（/workbench/launch）", () => {
    expect(
      resolveJumpTarget({ targetType: "START", businessKey: null, taskId: null, sourceLink: null }),
    ).toEqual({
      kind: "launch",
    });
  });

  it("DETAIL 无 businessKey + 安全 sourceLink → 站内链接；协议相对/空白/外链拒绝", () => {
    expect(
      resolveJumpTarget({
        targetType: "DETAIL",
        businessKey: null,
        taskId: null,
        sourceLink: "/workbench/launch",
      }),
    ).toEqual({ kind: "internal-link", path: "/workbench/launch" });
    expect(isSafeInternalPath("//evil.example.com")).toBe(false);
    expect(isSafeInternalPath("https://evil.example.com")).toBe(false);
    expect(isSafeInternalPath("/a b")).toBe(false);
    expect(isSafeInternalPath(null)).toBe(false);
    expect(
      resolveJumpTarget({ targetType: "DETAIL", businessKey: " ", taskId: null, sourceLink: "//x" })
        .kind,
    ).toBe("invalid");
  });

  it("未知 targetType / null 目标 → 降级不崩", () => {
    expect(resolveJumpTarget(null).kind).toBe("invalid");
    const route = resolveJumpTarget({
      targetType: "MAGIC" as never,
      businessKey: null,
      taskId: null,
      sourceLink: null,
    });
    expect(route.kind).toBe("invalid");
    expect((route as Extract<JumpRoute, { kind: "invalid" }>).reason).toBe("jumpDegradedTarget");
  });
});

describe("通知中心（/messages）", () => {
  function renderCenter(extraMounts: Record<string, ReactNode> = {}) {
    return renderWithRouter({
      initialPath: "/messages",
      mounts: {
        "/messages": page(<NotificationCenterPage />),
        "/workbench/orders/$businessKey": <div>工单详情占位</div>,
        "/workbench/launch": <div>发起面占位</div>,
        ...extraMounts,
      },
    });
  }

  it("summary 分类汇总栏 + 未读/已读行渲染", async () => {
    renderCenter();
    await waitFor(() => {
      expect(screen.getByText(/累计 3 条 · 未读 2 条/)).toBeTruthy();
    });
    expect(screen.getByText("workorder.overdue · 2/3")).toBeTruthy();
    expect(screen.getByText("工单已超期")).toBeTruthy();
    expect(screen.getAllByText("未读").length).toBeGreaterThan(0);
    expect(screen.getByText("SBWX20261118001")).toBeTruthy();
  });

  it("DETAIL 深链：jump-target → 已读回执（幂等头）→ 工单详情路由", async () => {
    stub.on("GET", /\/api\/notifications\/1\/jump-target$/, () =>
      envelope({
        targetType: "DETAIL",
        businessKey: "SBWX20261118001",
        taskId: null,
        sourceLink: null,
      }),
    );
    stub.on("POST", /\/api\/notifications\/1\/read$/, () => envelope(true));
    const { router } = renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(firstOpenButton());
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/SBWX20261118001");
    });
    const read = stub.calls.find((call) => call.method === "POST" && call.url.includes("/read"));
    expect(read).toBeTruthy();
    expect(read?.headers["idempotency-key"]).toBeTruthy();
  });

  it("START 深链 → 发起面路由", async () => {
    stub.on("GET", /\/api\/notifications\/1\/jump-target$/, () =>
      envelope({ targetType: "START", businessKey: null, taskId: null, sourceLink: null }),
    );
    const { router } = renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(firstOpenButton());
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/launch");
    });
  });

  it("TODO 无 businessKey → 降级 toast（taskId 透出）不跳不崩", async () => {
    stub.on("GET", /\/api\/notifications\/1\/jump-target$/, () =>
      envelope({ targetType: "TODO", businessKey: null, taskId: "task-9", sourceLink: null }),
    );
    const { router } = renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(firstOpenButton());
    await waitFor(() => {
      expect(screen.getByRole("status").textContent).toContain("task-9");
    });
    expect(router.state.location.pathname).toBe("/messages");
    // 降级不触发已读回执
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });

  it("jump-target 40406（越权同码防枚举）→ 降级 toast 不跳", async () => {
    stub.on("GET", /\/api\/notifications\/1\/jump-target$/, () => ({
      status: 404,
      body: { code: 40406, message: "NOTIFICATION_NOT_FOUND", traceId: "test" },
    }));
    const { router } = renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(firstOpenButton());
    await waitFor(() => {
      expect(screen.getByRole("status").textContent).toContain("40406");
    });
    expect(router.state.location.pathname).toBe("/messages");
  });

  it("已读幂等：重复已读返回 false 不判错（POST read 正常消费）", async () => {
    stub.on("GET", /\/api\/notifications\/1\/jump-target$/, () =>
      envelope({
        targetType: "DETAIL",
        businessKey: "SBWX20261118001",
        taskId: null,
        sourceLink: null,
      }),
    );
    stub.on("POST", /\/api\/notifications\/1\/read$/, () => envelope(false));
    const { router } = renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(firstOpenButton());
    // 幂等返回 false 仍完成跳转（不判错）
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/SBWX20261118001");
    });
  });

  it("单条已读按钮 + 全部已读（推进条数回显）", async () => {
    stub.on("POST", /\/api\/notifications\/1\/read$/, () => envelope(true));
    stub.on("POST", /\/api\/notifications\/read-all$/, () => envelope({ updated: 2 }));
    renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "标为已读" }));
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "POST" && call.url.endsWith("/notifications/1/read"),
        ),
      ).toBe(true);
    });
    fireEvent.click(screen.getByRole("button", { name: "全部已读" }));
    await waitFor(() => {
      expect(
        screen
          .getAllByRole("status")
          .map((element) => element.textContent)
          .join(""),
      ).toContain("推进 2 条");
    });
  });

  it("批量已读：可见未读 id 集合 POST batch-read", async () => {
    stub.on("POST", /\/api\/notifications\/batch-read$/, () => envelope({ updated: 1 }));
    renderCenter();
    await waitFor(() => {
      expect(screen.getByText("工单已超期")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "已读选中（1）" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/batch-read"));
      expect(post?.body).toEqual({ ids: [1] });
      expect(screen.getByRole("status").textContent).toContain("批量已读推进 1 条");
    });
  });
});
