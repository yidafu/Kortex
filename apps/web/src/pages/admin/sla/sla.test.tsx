import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { SlaPoliciesListPage } from "./sla-page";

// SLA 策略清单页测试（stubFetch 信封形桩）。覆盖：清单渲染、新建 POST 载荷
// （TTO/TTR/pause 结构 + 幂等头）与键冲突 40993 回显、编辑 CAS PUT 载荷（version 携带）
// 与版本冲突 40994 回显、启停 PUT（enabled 翻转 + version）。
// 错误码语义（SlaErrorCodes.kt 权威）：40993 = 创建键冲突 / 40994 = PUT·DELETE 乐观锁冲突。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const policy = (overrides: Record<string, unknown> = {}) => ({
  slaKey: "alert-response",
  name: "告警响应",
  enabled: true,
  tto: { type: "DURATION", duration: "PT2H" },
  ttr: { type: "ABSOLUTE" },
  calendarKey: null,
  pause: { suspended: true, delegate: false, waiting: false },
  ttoBreachAction: "REMIND",
  escalationKey: null,
  description: null,
  versionNo: 3,
  updateTime: null,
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

function renderPage() {
  return renderWithRouter({
    initialPath: "/admin/sla",
    mounts: { "/admin/sla": page(<SlaPoliciesListPage />) },
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  stub.on("GET", /\/api\/sla-policies\??.*$/, () => envelope([policy()]));
  stub.on("GET", /\/api\/escalation-policies$/, () => envelope([]));
});

afterEach(() => {
  stub.restore();
});

describe("SLA 策略清单（/admin/sla）", () => {
  it("清单渲染（键/名称/TTO 口径/越限动作/状态）", async () => {
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("alert-response")).toBeTruthy();
    });
    expect(screen.getByText("告警响应")).toBeTruthy();
    expect(screen.getByText("DURATION PT2H")).toBeTruthy();
    expect(screen.getByText("ABSOLUTE")).toBeTruthy();
    expect(screen.getByText("提醒 REMIND")).toBeTruthy();
    expect(screen.getAllByText("启用").length).toBeGreaterThan(0);
  });

  it("新建策略：POST 载荷（TTO DURATION/TTR ABSOLUTE/pause suspended 恒 true）+ 幂等头", async () => {
    stub.on("POST", /\/api\/sla-policies$/, () => envelope(policy()));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("alert-response")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建策略" }));
    fireEvent.change(await screen.findByPlaceholderText("alert-response"), {
      target: { value: "alert-response" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "告警响应" },
    });
    fireEvent.change(screen.getByRole("combobox", { name: "TTO（首次响应） 口径" }), {
      target: { value: "DURATION" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "时长（ISO-8601，如 PT2H）" }), {
      target: { value: "PT2H" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/sla-policies$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        slaKey: "alert-response",
        name: "告警响应",
        enabled: true,
        tto: { type: "DURATION", duration: "PT2H" },
        ttr: { type: "ABSOLUTE" },
        pause: { suspended: true, delegate: false, waiting: false },
        ttoBreachAction: "REMIND",
      });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
  });

  it("新建策略：slaKey 键冲突 40993 弹框内回显", async () => {
    stub.on("POST", /\/api\/sla-policies$/, () => ({
      status: 409,
      body: { code: 40993, message: "SLA_POLICY_KEY_CONFLICT", traceId: "test" },
    }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("alert-response")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建策略" }));
    fireEvent.change(await screen.findByPlaceholderText("alert-response"), {
      target: { value: "alert-response" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "告警响应" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "时长（ISO-8601，如 PT2H）" }), {
      target: { value: "PT2H" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const dialog = screen.getByRole("dialog");
      expect(within(dialog).getByText("slaKey 已存在（40993）")).toBeTruthy();
    });
  });

  it("编辑策略：CAS PUT 载荷（versionNo → version）+ 版本冲突 40994 回显", async () => {
    stub.on("PUT", /\/api\/sla-policies\/alert-response$/, () => ({
      status: 409,
      body: { code: 40994, message: "SLA_POLICY_VERSION_CONFLICT", traceId: "test" },
    }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("alert-response")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "编辑" }));
    await waitFor(() => {
      expect(screen.getByText(/编辑策略：alert-response/)).toBeTruthy();
    });
    const keyInput = screen.getByRole("textbox", { name: "slaKey" }) as HTMLInputElement;
    expect(keyInput.value).toBe("alert-response");
    expect(keyInput.disabled).toBe(true);
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "告警响应·改名" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && /\/api\/sla-policies\/alert-response$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({
        slaKey: "alert-response",
        name: "告警响应·改名",
        version: 3,
      });
      const dialog = screen.getByRole("dialog");
      expect(within(dialog).getByText("策略已被他处修改，请刷新重试（40994）")).toBeTruthy();
    });
  });

  it("启停：PUT 整行回填 enabled 翻转 + version 乐观锁", async () => {
    stub.on("PUT", /\/api\/sla-policies\/alert-response$/, () =>
      envelope(policy({ enabled: false })),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("alert-response")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "停用" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && /\/api\/sla-policies\/alert-response$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({ slaKey: "alert-response", enabled: false, version: 3 });
    });
  });
});
