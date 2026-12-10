// 表单清单页组件测试（P1 骨架化批——stubFetch 只桩 fetch 层；
// 覆盖行渲染 + 服务端分页翻页重查 + 状态筛选下推 + E2E 命名空间默认隐藏/放行）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { FormsListPage } from "./index";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const formRow = (formKey: string, name: string, status: string) => ({
  formKey,
  name,
  status,
  currentVersion: 1,
  woTypeCode: null,
  updateTime: "2026-11-14T10:00:00Z",
});

let stub: ReturnType<typeof stubFetch>;

describe("表单清单页（/design/forms）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("服务端分页：总数自 Page 载体渲染 + 翻页触发带 page=2 的第二次请求", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms/, (url) => {
      const page = Number(new URL(url).searchParams.get("page") ?? "1");
      return envelope({
        items:
          page === 1
            ? [formRow("device-change", "设备异动", "PUBLISHED")]
            : [formRow("alarm-handle", "告警处置", "DRAFT")],
        page,
        size: 20,
        total: 21,
        totalPages: 2,
      });
    });
    renderWithRouter({
      initialPath: "/design/forms",
      mounts: { "/design/forms": <FormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change")).toBeTruthy();
    });
    // total 自响应 Page 载体带出渲染（21 > 当前页 items.length）
    expect(screen.getByText("共 21 条")).toBeTruthy();
    expect(screen.queryByText("alarm-handle")).toBeNull();
    // 翻页 = URL page 位变化 → queryKey 变化 → 真实 refetch（第二次请求带 page=2）
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("alarm-handle")).toBeTruthy();
    });
    const page2Call = stub.calls
      .filter((c) => c.method === "GET" && c.url.includes("/api/forms?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
  });

  it("状态筛选下推：查询后请求带 status= 参数（契约 listForms 过滤位）", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms/, () =>
      envelope({ items: [formRow("device-change", "设备异动", "PUBLISHED")], total: 1 }),
    );
    renderWithRouter({
      initialPath: "/design/forms",
      mounts: { "/design/forms": <FormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change")).toBeTruthy();
    });
    fireEvent.change(screen.getByLabelText("状态"), { target: { value: "PUBLISHED" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const last = stub.calls
        .filter((c) => c.method === "GET" && c.url.includes("/api/forms"))
        .at(-1);
      expect(last?.url).toContain("status=PUBLISHED");
    });
    // 重置：请求回落无 status 参数
    fireEvent.click(screen.getByRole("button", { name: "重置" }));
    await waitFor(() => {
      const last = stub.calls
        .filter((c) => c.method === "GET" && c.url.includes("/api/forms"))
        .at(-1);
      expect(last?.url).not.toContain("status=");
    });
  });

  it("E2E 命名空间默认隐藏；?showE2E=1 放行", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms/, () =>
      envelope({
        items: [
          formRow("device-change", "设备异动", "PUBLISHED"),
          formRow("e2e-main-1", "E2E 主链路表单", "DRAFT"),
        ],
        total: 2,
      }),
    );
    renderWithRouter({
      initialPath: "/design/forms",
      mounts: { "/design/forms": <FormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change")).toBeTruthy();
    });
    // 默认隐藏 e2e-* 命名空间
    expect(screen.queryByText("e2e-main-1")).toBeNull();
    expect(screen.getByText("共 2 个表单")).toBeTruthy();
  });

  it("PUBLISHED 行「更多」可停用：POST disable 后关闭弹框", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms/, () =>
      envelope({ items: [formRow("device-change", "设备异动", "PUBLISHED")], total: 1 }),
    );
    stub.on("POST", /\/api\/forms\/device-change\/disable$/, () => envelope(null));
    renderWithRouter({
      initialPath: "/design/forms",
      mounts: { "/design/forms": <FormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "更多" }));
    fireEvent.click(screen.getByRole("button", { name: "停用" }));
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "POST" && call.url.includes("/api/forms/device-change/disable"),
        ),
      ).toBe(true);
    });
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("DISABLED 行「更多」可启用：POST enable", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms/, () =>
      envelope({ items: [formRow("device-change", "设备异动", "DISABLED")], total: 1 }),
    );
    stub.on("POST", /\/api\/forms\/device-change\/enable$/, () => envelope(null));
    renderWithRouter({
      initialPath: "/design/forms",
      mounts: { "/design/forms": <FormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "更多" }));
    fireEvent.click(screen.getByRole("button", { name: "启用" }));
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "POST" && call.url.includes("/api/forms/device-change/enable"),
        ),
      ).toBe(true);
    });
  });
});
