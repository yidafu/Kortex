import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { EscalationExecutionsPage } from "./executions-page";

// 档位执行记录查询页测试（stubFetch 信封形桩）。覆盖：空筛选守卫（至少其一——不发请求）、
// 查询载荷（businessKey + page/size query string）、后端 50101 降级态
// （Empty「实现随 S4」不判错死循环——retry: false 挂 query）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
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

function renderPage() {
  return renderWithRouter({
    initialPath: "/admin/sla/executions",
    mounts: { "/admin/sla/executions": page(<EscalationExecutionsPage />) },
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("档位执行记录查询（/admin/sla/executions）", () => {
  it("空筛选守卫：单号/升级链键均空点查询 → 页内提示且零请求", async () => {
    renderPage();
    // PageHeader 描述与筛选行 hint 同源文案两处
    expect((await screen.findAllByText("单号 / 升级链键至少填其一（契约查询前提）")).length).toBe(
      2,
    );
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    expect(await screen.findByText("请至少输入单号或升级链键再查询")).toBeTruthy();
    expect(
      stub.calls.filter((call) => call.url.includes("/api/escalation-executions")),
    ).toHaveLength(0);
  });

  it("查询载荷：businessKey + page/size 进 query string；200 呈现行集", async () => {
    stub.on("GET", /\/api\/escalation-executions/, () =>
      envelope({
        items: [
          {
            id: 11,
            escalationKey: "wo-critical-esc",
            objectType: "DOC",
            objectKey: "WO-9",
            businessKey: "WO-9",
            tierIndex: 0,
            triggerType: "TTO_BREACH",
            action: "REMIND",
            targets: ["role:dispatcher"],
            status: "SUCCESS",
            detail: null,
            executedAt: "2026-11-17T10:00:00Z",
          },
        ],
        total: 1,
        page: 1,
        size: 20,
      }),
    );
    renderPage();
    fireEvent.change(await screen.findByLabelText("单号（businessKey）"), {
      target: { value: "WO-9" },
    });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const get = stub.calls.find((call) => call.url.includes("/api/escalation-executions"));
      expect(get).toBeTruthy();
      expect(get?.url).toContain("businessKey=WO-9");
      expect(get?.url).toContain("page=1");
      expect(get?.url).toContain("size=20");
      expect(screen.getByText("wo-critical-esc")).toBeTruthy();
      expect(screen.getByText("REMIND")).toBeTruthy();
      expect(screen.getByText("成功")).toBeTruthy();
    });
  });

  it("后端 50101（S4 未到批）：降级 Empty 呈现、不判错死循环", async () => {
    stub.on("GET", /\/api\/escalation-executions/, () => ({
      status: 501,
      body: { code: 50101, message: "NOT_IMPLEMENTED", traceId: "test" },
    }));
    renderPage();
    fireEvent.change(await screen.findByLabelText("升级链键（escalationKey）"), {
      target: { value: "wo-critical-esc" },
    });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    expect(
      await screen.findByText(
        "档位执行记录查询随 S4 升级链执行批解锁——当前后端为契约先行占位（50101）",
      ),
    ).toBeTruthy();
    // 降级态无错误横幅、无重试风暴（retry: false——单请求）
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(
      stub.calls.filter((call) => call.url.includes("/api/escalation-executions")),
    ).toHaveLength(1);
    expect(screen.queryByText(/查询失败/)).toBeNull();
  });
});
