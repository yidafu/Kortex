// AppShell 测试（头像身份设置 + 通知中心铃铛未读角标——todo-list 任务 9b）。
// 覆盖：缺省身份渲染、设置落库生效、留空恢复缺省、取消不落库、
// 角标三态（count>0 渲染数值 / 99+ 封顶 / 0 不渲染）、铃铛点击 → /messages 深链。
// 点击一律走 fireEvent（act 包装同步刷帧——原生 .click() 异步批处理会读不到即时状态）；
// RouterProvider 首帧异步装配——挂载后首个查询必须 waitFor。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { AppShell } from "./app-shell";
import { ACTOR_STORAGE_KEY, DEFAULT_DEV_ACTOR, currentActorId } from "../lib/actor";
import { renderWithRouter } from "../test/render-with-router";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return node;
}

function mountShell(initialPath = "/shell"): ReturnType<typeof renderWithRouter> {
  return renderWithRouter({
    initialPath,
    mounts: {
      "/shell": page(
        <AppShell>
          <div>页面主体</div>
        </AppShell>,
      ),
      "/messages": <div>通知中心占位</div>,
    },
  });
}

describe("AppShell 头像身份设置", () => {
  beforeEach(async () => {
    await initLocale();
    globalThis.localStorage?.clear();
    clearToasts();
    stub = stubFetch();
    stub.on("GET", /\/api\/notifications\/unread-count$/, () => envelope({ count: 0 }));
  });

  afterEach(() => {
    stub.restore();
    clearToasts();
  });

  it("缺省渲染 dev-user 身份（可访问名可辨 + 点击入口）", async () => {
    mountShell();
    const avatar = await screen.findByRole("button", { name: /dev-user/ });
    expect(avatar).toHaveAccessibleName(/用户身份：dev-user/);
    expect(currentActorId()).toBe(DEFAULT_DEV_ACTOR);
  });

  it("设置身份保存后落库生效（后续请求头真源）", async () => {
    mountShell();
    fireEvent.click(await screen.findByRole("button", { name: /dev-user/ }));
    fireEvent.change(screen.getByLabelText("操作人 ID"), { target: { value: "wang-wei" } });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));

    expect(currentActorId()).toBe("wang-wei");
    expect(globalThis.localStorage?.getItem(ACTOR_STORAGE_KEY)).toBe("wang-wei");
    // 头像字与可访问名即时刷新 + toast 反馈
    await waitFor(() => {
      expect(screen.getByRole("button", { name: /用户身份：wang-wei/ })).toBeInTheDocument();
    });
    expect(screen.getByRole("status")).toHaveTextContent("身份已切换：wang-wei");
  });

  it("留空保存恢复缺省身份（落库值清除）", async () => {
    globalThis.localStorage?.setItem(ACTOR_STORAGE_KEY, "wang-wei");
    mountShell();
    fireEvent.click(await screen.findByRole("button", { name: /wang-wei/ }));
    fireEvent.change(screen.getByLabelText("操作人 ID"), { target: { value: "  " } });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));

    expect(currentActorId()).toBe(DEFAULT_DEV_ACTOR);
    expect(globalThis.localStorage?.getItem(ACTOR_STORAGE_KEY)).toBeNull();
    await waitFor(() => {
      expect(screen.getByRole("status")).toHaveTextContent("身份已切换：dev-user");
    });
  });

  it("取消关闭弹框不落库", async () => {
    mountShell();
    fireEvent.click(await screen.findByRole("button", { name: /dev-user/ }));
    fireEvent.change(screen.getByLabelText("操作人 ID"), { target: { value: "wang-wei" } });
    fireEvent.click(screen.getByRole("button", { name: "取消" }));

    expect(currentActorId()).toBe(DEFAULT_DEV_ACTOR);
    expect(screen.queryByLabelText("操作人 ID")).not.toBeInTheDocument();
  });
});

describe("AppShell 通知中心铃铛与未读角标（unread-count 轮询）", () => {
  beforeEach(async () => {
    await initLocale();
    globalThis.localStorage?.clear();
    clearToasts();
    stub = stubFetch();
  });

  afterEach(() => {
    stub.restore();
    clearToasts();
  });

  it("count > 0 渲染未读角标（数值直读 unread-count 端点）", async () => {
    stub.on("GET", /\/api\/notifications\/unread-count$/, () => envelope({ count: 3 }));
    mountShell();
    await waitFor(() => {
      expect(screen.getByText("3")).toBeTruthy();
    });
    const bell = screen.getByRole("button", { name: /通知中心/ });
    expect(bell).toBeTruthy();
    // 轮询请求确实发生（refetchInterval 消费口径）
    expect(stub.calls.some((call) => call.url.includes("/api/notifications/unread-count"))).toBe(
      true,
    );
  });

  it("count = 0 不渲染徽章（角标 0 隐没口径）", async () => {
    stub.on("GET", /\/api\/notifications\/unread-count$/, () => envelope({ count: 0 }));
    mountShell();
    await waitFor(() => {
      expect(stub.calls.some((call) => call.url.includes("/api/notifications/unread-count"))).toBe(
        true,
      );
    });
    expect(screen.queryByText(/^99\+$/)).toBeNull();
    // 角标数值位无内容（0 不渲染）
    const bell = screen.getByRole("button", { name: /通知中心/ });
    expect(bell.textContent).not.toMatch(/^\d/);
  });

  it("count > 99 封顶 99+", async () => {
    stub.on("GET", /\/api\/notifications\/unread-count$/, () => envelope({ count: 128 }));
    mountShell();
    await waitFor(() => {
      expect(screen.getByText("99+")).toBeTruthy();
    });
  });

  it("铃铛点击 → 通知中心路由", async () => {
    stub.on("GET", /\/api\/notifications\/unread-count$/, () => envelope({ count: 1 }));
    const { router } = mountShell();
    fireEvent.click(await screen.findByRole("button", { name: /通知中心/ }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/messages");
    });
  });

  it("unread-count 请求失败静默（壳不崩——角标隐没不阻塞）", async () => {
    stub.on("GET", /\/api\/notifications\/unread-count$/, () => ({
      status: 500,
      body: { code: 50001, message: "SERVER_ERROR", traceId: "test" },
    }));
    mountShell();
    await waitFor(() => {
      expect(stub.calls.some((call) => call.url.includes("/api/notifications/unread-count"))).toBe(
        true,
      );
    });
    // 壳级内容仍然在位
    expect(screen.getByText("页面主体")).toBeTruthy();
    expect(screen.getByRole("button", { name: /通知中心/ })).toBeTruthy();
  });
});
