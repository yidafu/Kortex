import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { SlaDeadlinesPage } from "./deadlines-page";

// 工单时限页测试（stubFetch 信封形桩）。覆盖：时限投影呈现（S2 已实现——结论/标记词表）、
// 任务级时钟记录 50101 降级态（S6 未到批）、404 空态（Empty「无时限记录」非错误横幅）。
// 挂账注记：契约无时限列表端点——本页为按单号点查形态（列表化随联裁）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const deadline = {
  businessKey: "WO-9",
  slaKey: "alert-response",
  status: "ACTIVE",
  docStatus: "PROCESSING",
  deadlineAt: "2026-11-17T12:00:00Z",
  dueAt: null,
  conclusion: "NONE",
  deadlineMark: "OVERDUE",
  suspended: false,
  urgeDeadlineAt: null,
  overdueAt: "2026-11-17T12:01:00Z",
  escalatedAt: null,
  updateTime: "2026-11-17T12:01:00Z",
};

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return (
    <>
      <ToastHost />
      {node}
    </>
  );
}

function renderPage() {
  return renderWithRouter({
    initialPath: "/admin/sla/deadlines",
    mounts: { "/admin/sla/deadlines": page(<SlaDeadlinesPage />) },
  });
}

function queryByBusinessKey(key: string) {
  fireEvent.change(screen.getByLabelText("单号（businessKey）"), { target: { value: key } });
  fireEvent.click(screen.getByRole("button", { name: "查询" }));
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("工单时限（/admin/sla/deadlines）", () => {
  it("空单号守卫 + 200 呈现：时限投影行集 + 任务时钟 50101 降级态", async () => {
    stub.on("GET", /\/api\/documents\/WO-9\/deadline$/, () => envelope(deadline));
    stub.on("GET", /\/api\/documents\/WO-9\/task-deadlines$/, () => ({
      status: 501,
      body: { code: 50101, message: "NOT_IMPLEMENTED", traceId: "test" },
    }));
    renderPage();
    // RouterProvider 首帧异步装配——首个查询必须 findBy（app-shell 测试先例注记）
    expect(await screen.findByRole("button", { name: "查询" })).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    expect(await screen.findByText("请输入单号后查询")).toBeTruthy();
    expect(stub.calls.filter((call) => call.url.includes("/api/documents/"))).toHaveLength(0);

    queryByBusinessKey("WO-9");
    await waitFor(() => {
      expect(screen.getByText("alert-response")).toBeTruthy();
    });
    expect(screen.getByText("ACTIVE")).toBeTruthy();
    expect(screen.getByText("PROCESSING")).toBeTruthy();
    expect(screen.getByText("OVERDUE")).toBeTruthy();
    expect(screen.getByText("2026-11-17T12:00:00Z")).toBeTruthy();
    // 任务级时钟（S6 未到批）= 降级 Empty，非错误横幅
    expect(
      await screen.findByText(
        "任务级时钟记录随 S6 任务面供给批解锁——当前后端为契约先行占位（50101）",
      ),
    ).toBeTruthy();
    expect(screen.queryByText(/查询失败/)).toBeNull();
  });

  it("404 空态：无时限记录 Empty（非错误横幅）", async () => {
    stub.on("GET", /\/api\/documents\/WO-404\/deadline$/, () => ({
      status: 404,
      body: { code: 40493, message: "DEADLINE_NOT_FOUND", traceId: "test" },
    }));
    stub.on("GET", /\/api\/documents\/WO-404\/task-deadlines$/, () => ({
      status: 404,
      body: { code: 40493, message: "DEADLINE_NOT_FOUND", traceId: "test" },
    }));
    renderPage();
    expect(await screen.findByRole("button", { name: "查询" })).toBeTruthy();
    queryByBusinessKey("WO-404");
    // 投影块与任务块两段各渲染一个「无时限记录」空态（同键复用——非错误横幅口径）
    expect((await screen.findAllByText("无时限记录")).length).toBe(2);
    expect(screen.queryByText(/查询失败/)).toBeNull();
  });
});
