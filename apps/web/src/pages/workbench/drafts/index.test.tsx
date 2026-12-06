// 草稿箱页测试（路由布局方案 M2——列集渲染 / 继续填报导航（formKey 反查恢复语义迁移）/
// 删除 Dialog 确认链（禁原生 confirm）/ 关键词客户端过滤 / E2E 数据卫生。
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { renderWithRouter } from "../../../test/render-with-router";
import { clearToasts, ToastHost } from "@kortex/ui";
import { WorkbenchDraftsPage } from "./index";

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

const DRAFT_A = {
  draftId: "d1",
  formKey: "w1",
  title: "机房巡检草稿",
  schemaVersion: 3,
  versionNo: 2,
  updatedAt: "2026-11-24T10:00:00Z",
};

const DRAFT_E2E = {
  draftId: "d2",
  formKey: "k2_e2e_form",
  title: "e2e 草稿",
  schemaVersion: 1,
  versionNo: 1,
  updatedAt: "2026-11-24T09:00:00Z",
};

function mountDrafts() {
  const stub = trackedStub();
  stub.on("GET", /\/api\/form-data\/drafts\?/, () =>
    envelope({ items: [DRAFT_A, DRAFT_E2E], total: 2 }),
  );
  return {
    stub,
    ...renderWithRouter({
      initialPath: "/workbench/drafts",
      mounts: {
        "/workbench/drafts": (
          <>
            <WorkbenchDraftsPage />
            <ToastHost />
          </>
        ),
        "/workbench/orders/new/$formKey": <div>FILL_STUB</div>,
        "/workbench/orders/new": <div>NEW_STUB</div>,
      },
    }),
  };
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("草稿箱页", () => {
  it("列集渲染：标题 / 表单 / 暂存时间；E2E 行默认隐藏，切开关可见", async () => {
    mountDrafts();
    await waitFor(() => expect(screen.getByText("机房巡检草稿")).toBeTruthy());
    expect(screen.getByText("w1")).toBeTruthy();
    expect(screen.getByText("2026-11-24 10:00")).toBeTruthy();
    expect(screen.queryByText("e2e 草稿")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "显示测试数据" }));
    await waitFor(() => expect(screen.getByText("e2e 草稿")).toBeTruthy());
  });

  it("继续填报 → /workbench/orders/new/$formKey（草稿恢复由填报页 formKey 反查承接）", async () => {
    const { router } = mountDrafts();
    await waitFor(() => expect(screen.getByText("机房巡检草稿")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "继续填报" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/new/w1");
    });
    expect(screen.getByText("FILL_STUB")).toBeTruthy();
  });

  it("删除：Dialog 确认 → DELETE 请求 + 行移除（invalidate）", async () => {
    const { stub } = mountDrafts();
    // stubFetch 的 Response 构造对 204+body 抛 RangeError——以 200 成功信封等价承载（门面只认 code=0）
    stub.on("DELETE", /\/api\/form-data\/drafts\/d1$/, () =>
      envelope({ code: 0, message: "OK", data: null, traceId: "t" }),
    );
    await waitFor(() => expect(screen.getByText("机房巡检草稿")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    // 确认弹框出现
    expect(screen.getByText("确认删除该草稿？删除后不可恢复。")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "DELETE" && call.url.includes("/api/form-data/drafts/d1"),
        ),
      ).toBe(true);
    });
    await waitFor(() => expect(screen.getByText("草稿已删除")).toBeTruthy());
  });

  it("关键词过滤（客户端降级——契约无 keyword 参数）+ 空态", async () => {
    mountDrafts();
    await waitFor(() => expect(screen.getByText("机房巡检草稿")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("关键词"), { target: { value: "巡检" } });
    // 客户端过滤即时生效（无新请求）
    await waitFor(() => expect(screen.getByText("机房巡检草稿")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("关键词"), { target: { value: "不匹配" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => expect(screen.getByText("无符合条件的草稿")).toBeTruthy());
    expect(screen.getByRole("button", { name: "清空筛选" })).toBeTruthy();
  });

  it("无草稿空态 → 引导发起工单", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/drafts\?/, () => envelope({ items: [], total: 0 }));
    const { router } = renderWithRouter({
      initialPath: "/workbench/drafts",
      mounts: {
        "/workbench/drafts": (
          <>
            <WorkbenchDraftsPage />
            <ToastHost />
          </>
        ),
        "/workbench/orders/new": <div>NEW_STUB</div>,
      },
    });
    expect(await screen.findByText("暂无草稿——发起工单停手 30 秒自动暂存")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "发起工单" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/new");
    });
  });
});
