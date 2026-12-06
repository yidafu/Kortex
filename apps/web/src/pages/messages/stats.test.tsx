import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { MessageStatsPage } from "./stats-page";
import { ensureMessagesStrings } from "./strings";

// 通知统计页测试（/messages/stats——11 字段口径直读）。覆盖：KPI 条渲染（含成功率 null 态与
// 百分位换算）、今日按渠道发送分布、刷新按钮 refetch。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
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

describe("通知统计（/messages/stats）", () => {
  function renderStats(summary: Record<string, unknown>) {
    stub.on("GET", /\/api\/message\/stats\/summary$/, () => envelope(summary));
    return renderWithRouter({
      initialPath: "/admin/messages/stats",
      mounts: { "/admin/messages/stats": page(<MessageStatsPage />) },
    });
  }

  it("KPI 条渲染（成功率百分位换算）+ 渠道分布表", async () => {
    renderStats({
      total: 100,
      pending: 5,
      sending: 2,
      retrying: 3,
      sentLast24h: 80,
      dead: 13,
      deadUnhandled: 1,
      sentToday: 40,
      successRate24h: 0.95,
      mergedLast24h: 6,
      sentTodayByChannel: { "in-site": 32, email: 8 },
    });
    await waitFor(() => {
      expect(screen.getByText("100")).toBeTruthy();
    });
    expect(screen.getByText("13")).toBeTruthy();
    expect(screen.getByText("95.0%")).toBeTruthy();
    expect(screen.getByText("今日按渠道发送分布")).toBeTruthy();
    expect(screen.getByText("in-site")).toBeTruthy();
    expect(screen.getByText("32")).toBeTruthy();
    expect(screen.getByText("8")).toBeTruthy();
  });

  it("成功率无尝试 = null 态呈现（尝试链口径不落假 0）", async () => {
    renderStats({
      total: 0,
      pending: 0,
      sending: 0,
      retrying: 0,
      sentLast24h: 0,
      dead: 0,
      deadUnhandled: 0,
      sentToday: 0,
      successRate24h: null,
      mergedLast24h: 0,
      sentTodayByChannel: {},
    });
    await waitFor(() => {
      expect(screen.getByText("无尝试")).toBeTruthy();
    });
    expect(screen.getByText("今日暂无发送")).toBeTruthy();
  });

  it("刷新按钮 refetch（stats summary 二次请求）", async () => {
    renderStats({
      total: 1,
      pending: 0,
      sending: 0,
      retrying: 0,
      sentLast24h: 0,
      dead: 0,
      deadUnhandled: 0,
      sentToday: 0,
      successRate24h: null,
      mergedLast24h: 0,
      sentTodayByChannel: {},
    });
    await waitFor(() => {
      expect(screen.getByText("1")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "刷新" }));
    await waitFor(() => {
      const calls = stub.calls.filter((call) => call.url.includes("/api/message/stats/summary"));
      expect(calls.length).toBeGreaterThanOrEqual(2);
    });
  });
});
