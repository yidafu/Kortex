import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { OutboxPage } from "./outbox-page";
import { ensureMessagesStrings } from "./strings";

// 发送与死信页测试（/messages/outbox——todo-list 任务 9b 测试要点②状态机视图）。
// 覆盖：投递状态分布条（stats 直读）、发送记录状态机视图（PENDING/SENDING/SENT/DEAD chips）+
// status 筛选、死信页签（UNHANDLED 行操作位）、重发幂等头 + 成功 toast、40973 前置回显、
// 丢弃、CSV 导出（text/csv 直下载旁路信封——URL.createObjectURL jsdom 桩）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const auditMessage = (overrides: Record<string, unknown> = {}) => ({
  id: 11,
  businessKey: "SBWX20261118001",
  eventId: "evt-1",
  uniqueId: "uid-1",
  traceId: "trace-1",
  ruleKey: "sla-deadline-urge",
  ruleVersion: 2,
  templateKey: "tpl-urge",
  templateVersion: 1,
  channelKey: "in-site",
  recipientId: "wang-wei",
  recipientName: "王伟",
  recipientType: "TO",
  title: "催办：告警工单",
  body: null,
  mergeGroupKey: null,
  status: "PENDING",
  sendingSince: null,
  retryCount: 1,
  maxRetry: 8,
  nextAttemptAt: "2026-11-19T00:05:00Z",
  lastError: null,
  sentAt: null,
  manualResent: false,
  eventType: "workorder.deadline.urge",
  eventOccurredAt: "2026-11-18T23:00:00Z",
  actorUsername: null,
  createTime: "2026-11-18T23:00:01Z",
  updateTime: null,
  ...overrides,
});

const deadLetter = (overrides: Record<string, unknown> = {}) => ({
  id: 7,
  messageId: 11,
  uniqueId: "uid-1",
  eventId: "evt-1",
  businessKey: "SBWX20261118001",
  ruleKey: "sla-deadline-urge",
  channelKey: "in-site",
  recipientId: "wang-wei",
  title: "催办：告警工单",
  failReason: "CHANNEL_DOWN: in-site adapter missing",
  retryCount: 8,
  deadAt: "2026-11-18T23:30:00Z",
  handleStatus: "UNHANDLED",
  handledBy: null,
  handleNote: null,
  handleTime: null,
  createTime: "2026-11-18T23:30:00Z",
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

beforeEach(async () => {
  await initLocale();
  ensureMessagesStrings();
  clearToasts();
  stub = stubFetch();
  stub.on("GET", /\/api\/message\/stats\/summary$/, () =>
    envelope({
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
      sentTodayByChannel: { "in-site": 40 },
    }),
  );
  stub.on("GET", /\/api\/message\/audit\/messages(\?|$)/, () =>
    envelope({
      items: [
        auditMessage(),
        auditMessage({
          id: 12,
          status: "DEAD",
          title: "超期：告警工单",
          retryCount: 3,
          nextAttemptAt: null,
          sentAt: "2026-11-18T23:59:00Z",
        }),
      ],
      total: 2,
    }),
  );
  stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
    envelope({ items: [deadLetter()], total: 1 }),
  );
  // jsdom 无 createObjectURL/revokeObjectURL——CSV 下载路径桩（真实语义在产物冒烟/E2E）
  Object.defineProperty(URL, "createObjectURL", {
    value: vi.fn(() => "blob:stub"),
    writable: true,
  });
  Object.defineProperty(URL, "revokeObjectURL", { value: vi.fn(), writable: true });
});

afterEach(() => {
  stub.restore();
  clearToasts();
});

describe("发送与死信（/messages/outbox）", () => {
  function renderOutbox() {
    return renderWithRouter({
      initialPath: "/messages/outbox",
      mounts: { "/messages/outbox": page(<OutboxPage />) },
    });
  }

  it("状态机视图：分布条 + 发送记录列表 + 状态 chips", async () => {
    renderOutbox();
    await waitFor(() => {
      expect(screen.getByText("PENDING 5")).toBeTruthy();
    });
    expect(screen.getByText("SENDING 2")).toBeTruthy();
    expect(screen.getByText("SENT 80")).toBeTruthy();
    expect(screen.getByText("DEAD 13")).toBeTruthy();
    await waitFor(() => {
      expect(screen.getByText("催办：告警工单")).toBeTruthy();
    });
    expect(screen.getByText("1/8")).toBeTruthy();
    expect(screen.getByText("2026-11-19T00:05:00Z")).toBeTruthy();
  });

  it("status 筛选下推契约参数", async () => {
    renderOutbox();
    await waitFor(() => {
      expect(screen.getByText("催办：告警工单")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("combobox", { name: "投递状态" }), {
      target: { value: "DEAD" },
    });
    await waitFor(() => {
      const deadCall = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/message/audit/messages"))
        .at(-1);
      expect(deadCall?.url).toContain("status=DEAD");
    });
  });

  it("死信页签：UNHANDLED 行渲染重发/丢弃操作位", async () => {
    renderOutbox();
    await waitFor(() => {
      expect(screen.getByText("PENDING 5")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("tab", { name: "死信" }));
    await waitFor(() => {
      expect(screen.getByText(/CHANNEL_DOWN/)).toBeTruthy();
    });
    expect(screen.getByText("未处置")).toBeTruthy();
    expect(screen.getByRole("button", { name: "重发" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "丢弃" })).toBeTruthy();
    // 已处置行无操作位（handleStatus != UNHANDLED → 恒无按钮）——桩仅 UNHANDLED 行
  });

  it("重发：POST resend（幂等头）+ 成功 toast（复位消息行 id 回显）", async () => {
    stub.on("POST", /\/api\/message\/dead-letters\/7\/resend$/, () => envelope(11));
    renderOutbox();
    fireEvent.click(await screen.findByRole("tab", { name: "死信" }));
    fireEvent.click(await screen.findByRole("button", { name: "重发" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/resend"),
      );
      expect(post).toBeTruthy();
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      expect(screen.getByRole("status").textContent).toContain("复位消息行 11");
    });
  });

  it("重发前置不满足 40973 → 错误回显（UNHANDLED ∧ DEAD 前置口径）", async () => {
    stub.on("POST", /\/api\/message\/dead-letters\/7\/resend$/, () => ({
      status: 409,
      body: { code: 40973, message: "DEAD_LETTER_PREREQUISITE", traceId: "test" },
    }));
    renderOutbox();
    fireEvent.click(await screen.findByRole("tab", { name: "死信" }));
    fireEvent.click(await screen.findByRole("button", { name: "重发" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("40973");
    });
  });

  it("丢弃：POST discard + 成功 toast", async () => {
    stub.on("POST", /\/api\/message\/dead-letters\/7\/discard$/, () => envelope(true));
    renderOutbox();
    fireEvent.click(await screen.findByRole("tab", { name: "死信" }));
    fireEvent.click(await screen.findByRole("button", { name: "丢弃" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/discard"),
      );
      expect(post).toBeTruthy();
      expect(screen.getByRole("status").textContent).toContain("已丢弃");
    });
  });

  it("CSV 导出：raw fetch 直下载（handleStatus 下推 + text/csv 体）", async () => {
    stub.on("GET", /\/api\/message\/dead-letters\/export/, () => ({
      status: 200,
      body: "id,message_id\r\n7,11\r\n",
      headers: { "content-type": "text/csv" },
    }));
    renderOutbox();
    fireEvent.click(await screen.findByRole("tab", { name: "死信" }));
    fireEvent.click(await screen.findByRole("button", { name: "导出 CSV" }));
    await waitFor(() => {
      const get = stub.calls.find((call) => call.url.includes("/export"));
      expect(get).toBeTruthy();
    });
  });

  it("死信筛选 handleStatus 下推", async () => {
    renderOutbox();
    fireEvent.click(await screen.findByRole("tab", { name: "死信" }));
    fireEvent.change(screen.getByRole("combobox", { name: "处置状态" }), {
      target: { value: "RESENT" },
    });
    await waitFor(() => {
      const call = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/message/dead-letters"))
        .filter((call) => !call.url.includes("export"))
        .at(-1);
      expect(call?.url).toContain("handleStatus=RESENT");
    });
  });
});
