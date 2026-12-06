import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { ChannelDetailPage } from "./channel-detail-page";
import { ChannelsListPage } from "./channels-page";
import { ensureMessagesStrings } from "./strings";

// 渠道页族测试（清单 + 详情配置面）。覆盖：清单三态健康位、详情回显（限速/重试/超时/启停）、
// configSchema 动态渲染（encrypted 字段密码态 + 保留既有提示）、PUT 载荷（versionNo 乐观锁 +
// 字段级合并透传）、超时约束前端预检（< 300s）、探活 POST + 健康留痕记录、用量表。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const channel = (overrides: Record<string, unknown> = {}) => ({
  channelKey: "in-site",
  source: "CORE",
  name: "站内信",
  defaultTemplateKey: null,
  configSchema: null,
  rateLimitPerMin: 60,
  retryMax: 8,
  sendTimeoutSec: 30,
  status: "ENABLED",
  healthStatus: "OK",
  lastHealthAt: "2026-11-18T23:00:00Z",
  versionNo: 4,
  createTime: null,
  updateTime: null,
  ...overrides,
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return node;
}

beforeEach(async () => {
  await initLocale();
  ensureMessagesStrings();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("渠道清单（/messages/channels）", () => {
  it("清单渲染（健康三态 + 注册资产口径）", async () => {
    stub.on("GET", /\/api\/message\/channels$/, () =>
      envelope([
        channel(),
        channel({ channelKey: "email", healthStatus: "FAULT", status: "DISABLED" }),
        channel({ channelKey: "webhook", healthStatus: "UNKNOWN" }),
      ]),
    );
    renderWithRouter({
      initialPath: "/admin/messages/channels",
      mounts: { "/admin/messages/channels": page(<ChannelsListPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("in-site")).toBeTruthy();
    });
    expect(screen.getByText("email")).toBeTruthy();
    expect(screen.getByText("webhook")).toBeTruthy();
    expect(screen.getAllByText("正常").length).toBeGreaterThan(0);
    expect(screen.getByText("故障")).toBeTruthy();
    expect(screen.getByText("未知")).toBeTruthy();
    expect(screen.getByText(/注册资产 D12 无新建/)).toBeTruthy();
  });
});

describe("渠道详情（/messages/channels/$channelKey）", () => {
  function renderDetail(overrides: Record<string, unknown> = {}) {
    stub.on("GET", /\/api\/message\/channels\/in-site$/, () => envelope(channel(overrides)));
    return renderWithRouter({
      initialPath: "/admin/messages/channels/in-site",
      mounts: {
        "/admin/messages/channels/$channelKey": page(<ChannelDetailPage />),
      },
    });
  }

  it("详情回显 + 保存 PUT 载荷（versionNo 回传 + 字段级合并透传）", async () => {
    renderDetail();
    await waitFor(() => {
      expect((screen.getByRole("textbox", { name: "名称" }) as HTMLInputElement).value).toBe(
        "站内信",
      );
    });
    stub.on("PUT", /\/api\/message\/channels\/in-site$/, () => envelope(channel()));
    fireEvent.change(screen.getByRole("spinbutton", { name: "限速（条/分钟，0 = 不限速）" }), {
      target: { value: "120" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find((call) => call.method === "PUT");
      expect(put?.body).toMatchObject({
        name: "站内信",
        rateLimitPerMin: 120,
        retryMax: 8,
        sendTimeoutSec: 30,
        status: "ENABLED",
        versionNo: 4,
      });
    });
  });

  it("sendTimeout ≥ 300 → 前端预检（悬挂回收窗硬约束）不发 PUT", async () => {
    renderDetail();
    await waitFor(() => {
      expect(screen.getByRole("textbox", { name: "名称" })).toBeTruthy();
    });
    fireEvent.change(
      screen.getByRole("spinbutton", { name: "发送超时（秒，硬约束 < 悬挂回收窗 300s）" }),
      {
        target: { value: "300" },
      },
    );
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("300");
    });
    expect(stub.calls.some((call) => call.method === "PUT")).toBe(false);
  });

  it("configSchema 动态渲染（encrypted 密码态 + 保留既有提示）", async () => {
    renderDetail({
      configSchema: {
        fields: [
          { key: "appSecret", label: "应用密钥", type: "string", encrypted: true, required: true },
          { key: "webhookUrl", label: "回调地址", type: "string" },
        ],
      },
    });
    await waitFor(() => {
      expect(
        screen.getByText("扩展配置（按 configSchema 渲染；encrypted 字段密码态）"),
      ).toBeTruthy();
    });
    const secret = screen.getByLabelText("应用密钥") as HTMLInputElement;
    expect(secret.getAttribute("type")).toBe("password");
    expect(screen.getByLabelText("回调地址")).toBeTruthy();
    expect(screen.getByText(/未回传保持既有/)).toBeTruthy();
  });

  it("探活 POST + 结论回显 + 健康留痕记录渲染", async () => {
    stub.on("GET", /\/api\/message\/channels\/in-site\/health-records\??.*$/, () =>
      envelope({
        items: [
          {
            channelKey: "in-site",
            healthy: true,
            detail: "OK",
            checkedBy: "SYSTEM",
            checkedAt: "2026-11-18T22:00:00Z",
          },
          {
            channelKey: "in-site",
            healthy: false,
            detail: "TIMEOUT",
            checkedBy: "wang-wei",
            checkedAt: "2026-11-18T21:00:00Z",
          },
        ],
        total: 2,
      }),
    );
    stub.on("GET", /\/api\/message\/channels\/in-site\/usage$/, () =>
      envelope({
        channelKey: "in-site",
        ruleCount: 3,
        templateCount: 5,
        deliverySentLast24h: 40,
        deliveryFailedLast24h: 1,
      }),
    );
    stub.on("POST", /\/api\/message\/channels\/in-site\/health-check$/, () =>
      envelope({
        channelKey: "in-site",
        healthy: true,
        detail: "adapter ok",
        checkedAt: "2026-11-18T23:00:00Z",
      }),
    );
    renderDetail();
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "立即探活" })).toBeTruthy();
    });
    // 用量表渲染（异步装载——waitFor）
    await waitFor(() => {
      expect(screen.getByText("40")).toBeTruthy();
    });
    expect(screen.getByText("3")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "立即探活" }));
    await waitFor(() => {
      expect(
        stub.calls.some((call) => call.method === "POST" && call.url.includes("/health-check")),
      ).toBe(true);
      expect(screen.getByText(/探活正常/)).toBeTruthy();
    });
    await waitFor(() => {
      expect(screen.getByText("TIMEOUT")).toBeTruthy();
    });
  });
});
