// 流程表单清单页组件测试（P1——stubFetch 只桩 fetch 层，表单设计器核心设计 §2-6 口径）。
// 覆盖：501 占位降级横幅 / 行渲染与徽标 / 筛选请求形态 / 新建（POST /forms）载荷与工作台跳转。
import { screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { FlowFormsListPage } from "./index";
import { renderWithRouter } from "../../../test/render-with-router";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const summary = (formKey: string, status: string, release: number | null) => ({
  formKey,
  name: `${formKey} 名称`,
  woTypeCode: "010204",
  processDefKey: null,
  status,
  latestReleaseVersion: release,
  updatedAt: "2026-11-14T10:00:00Z",
});

let stub: ReturnType<typeof stubFetch>;

describe("流程表单清单页", () => {
  afterEach(() => {
    stub.restore();
  });

  it("501 占位端点 → 降级横幅呈现（页面框架保留，不崩页）", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/flow-forms/, () => ({
      status: 501,
      body: { code: 50101, message: "not implemented", traceId: "t" },
    }));
    renderWithRouter({
      initialPath: "/design/flow-forms",
      mounts: { "/design/flow-forms": <FlowFormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText(/随 R15-4 批解锁/)).toBeTruthy();
    });
    // 页面框架保留：筛选与表头照常渲染
    expect(screen.getByText("formKey")).toBeTruthy();
    expect(screen.getAllByText("状态").length).toBeGreaterThan(0);
  });

  it("清单行渲染：状态徽标 + 版本徽标 + 更新时间；请求携带分页与筛选参数", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/flow-forms/, () =>
      envelope({
        items: [summary("device-change", "PUBLISHED", 5), summary("alarm-handle", "DRAFT", null)],
        page: 1,
        size: 20,
        total: 2,
        totalPages: 1,
      }),
    );
    renderWithRouter({
      initialPath: "/design/flow-forms",
      mounts: { "/design/flow-forms": <FlowFormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change 名称")).toBeTruthy();
    });
    expect(screen.getByText("v5")).toBeTruthy();
    expect(screen.getByText("—")).toBeTruthy();
    expect(screen.getAllByText("2026-11-14 10:00").length).toBe(2);
    const call = stub.calls.find((c) => c.method === "GET" && c.url.includes("/api/flow-forms"));
    expect(call?.url).toContain("page=1");
    expect(call?.url).toContain("size=20");
  });

  it("状态筛选变更触发带 status/woType 参数的重查", async () => {
    await initLocale();
    stub = stubFetch();
    const { fireEvent } = await import("@testing-library/react");
    stub.on("GET", /\/api\/flow-forms/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    renderWithRouter({
      initialPath: "/design/flow-forms",
      mounts: { "/design/flow-forms": <FlowFormsListPage /> },
    });
    await waitFor(() => {
      expect(stub.calls.some((c) => c.url.includes("/api/flow-forms"))).toBe(true);
    });
    fireEvent.change(screen.getByLabelText("工单类型（编码）"), { target: { value: "010204" } });
    fireEvent.change(screen.getByLabelText("状态"), { target: { value: "PUBLISHED" } });
    await waitFor(() => {
      const last = stub.calls.filter((c) => c.url.includes("/api/flow-forms")).at(-1);
      expect(last?.url).toContain("status=PUBLISHED");
      expect(last?.url).toContain("woType=010204");
    });
  });

  it("新建流程表单：POST /forms 载荷形态 + 成功后跳转七步工作台", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/flow-forms/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    let created = false;
    stub.on("POST", /\/api\/forms$/, () => {
      created = true;
      return envelope({ formKey: "device-change", name: "设备异动申请" });
    });
    const { router } = renderWithRouter({
      initialPath: "/design/flow-forms",
      mounts: {
        "/design/flow-forms": <FlowFormsListPage />,
        "/design/flow-forms/$formKey": <div data-testid="wb-dest" />,
      },
    });
    const { fireEvent } = await import("@testing-library/react");
    fireEvent.click(screen.getByRole("button", { name: "新建流程表单" }));
    fireEvent.change(screen.getByLabelText("formKey"), { target: { value: "device-change" } });
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "设备异动申请" } });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      expect(created).toBe(true);
    });
    // openapi-fetch 0.17 经 Request 对象调 fetch——载荷断言走 stub.calls 记录（C8 实证口径）
    const post = stub.calls.find((c) => c.method === "POST" && c.url.endsWith("/api/forms"));
    expect(post?.body).toEqual({ formKey: "device-change", name: "设备异动申请" });
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/flow-forms/device-change");
    });
  });
});
