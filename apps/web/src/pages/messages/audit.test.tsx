import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { AuditDetailPage } from "./audit-detail-page";
import { AuditListPage } from "./audit-page";
import { ensureMessagesStrings } from "./strings";

// 消息审计页族测试（清单四键检索 + 详情三段串联——「为什么没收到」六步口径产品化数据源）。
// 覆盖：清单筛选下推（businessKey/status）、合并行/人工重发标、40302 参与视角拒绝回显、
// 详情三段（消息段/事件段/尝试链升序）、事件段缺位（事件行清理后归因 null）、站内信回执。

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
  status: "SENT",
  sendingSince: null,
  retryCount: 0,
  maxRetry: 8,
  nextAttemptAt: null,
  lastError: null,
  sentAt: "2026-11-18T23:01:00Z",
  manualResent: false,
  eventType: "workorder.deadline.urge",
  eventOccurredAt: "2026-11-18T23:00:00Z",
  actorUsername: "wang-wei",
  createTime: "2026-11-18T23:00:01Z",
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

describe("审计清单（/messages/audit）", () => {
  it("清单渲染 + 筛选下推契约参数（businessKey/status）", async () => {
    stub.on("GET", /\/api\/message\/audit\/messages(\?|$)/, () =>
      envelope({
        items: [
          auditMessage(),
          auditMessage({
            id: 12,
            title: "催办：热线工单",
            recipientId: "li-si",
            ruleKey: "wo-overdue",
            ruleVersion: 1,
            status: "PENDING",
            retryCount: 3,
            lastError: "CHANNEL_DOWN: adapter missing",
            mergeGroupKey: "grp-1",
            manualResent: true,
          }),
        ],
        total: 2,
      }),
    );
    renderWithRouter({
      initialPath: "/admin/messages/audit",
      mounts: { "/admin/messages/audit": page(<AuditListPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("催办：告警工单")).toBeTruthy();
    });
    expect(screen.getByText("wang-wei")).toBeTruthy();
    expect(screen.getByText("sla-deadline-urge · v2")).toBeTruthy();
    expect(screen.getByText("最近错误：CHANNEL_DOWN: adapter missing")).toBeTruthy();
    expect(screen.getByText("合并行（grp-1）")).toBeTruthy();
    expect(screen.getByText("人工重发过")).toBeTruthy();
    fireEvent.change(screen.getByRole("textbox", { name: "businessKey" }), {
      target: { value: "SBWX20261118001" },
    });
    fireEvent.change(screen.getByRole("combobox", { name: "投递状态" }), {
      target: { value: "SENT" },
    });
    await waitFor(() => {
      const call = stub.calls
        .filter((call) => call.url.includes("/api/message/audit/messages"))
        .at(-1);
      expect(call?.url).toContain("businessKey=SBWX20261118001");
      expect(call?.url).toContain("status=SENT");
    });
  });

  it("40302 参与视角拒绝 → 错误横幅（businessKey 限定参与关系自证）", async () => {
    stub.on("GET", /\/api\/message\/audit\/messages(\?|$)/, () => ({
      status: 403,
      body: { code: 40302, message: "DATA_VIEW_DENIED", traceId: "test" },
    }));
    renderWithRouter({
      initialPath: "/admin/messages/audit",
      mounts: { "/admin/messages/audit": page(<AuditListPage />) },
    });
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("40302");
    });
  });
});

describe("审计详情三段（/messages/audit/$id）", () => {
  function renderDetail(detail: Record<string, unknown>) {
    stub.on("GET", /\/api\/message\/audit\/messages\/11$/, () => envelope(detail));
    return renderWithRouter({
      initialPath: "/admin/messages/audit/11",
      mounts: { "/admin/messages/audit/$id": page(<AuditDetailPage />) },
    });
  }

  it("三段串联：消息段 + 事件段 + 尝试链升序 + 站内信回执", async () => {
    renderDetail({
      message: auditMessage(),
      event: {
        eventId: "evt-1",
        eventType: "workorder.deadline.urge",
        occurredAt: "2026-11-18T23:00:00Z",
        actorSnapshot: "wang-wei",
        traceId: "trace-1",
        businessKey: "SBWX20261118001",
        formKey: "wo_alarm",
        taskId: null,
        status: "MATCHED",
        matchResult: "sla-deadline-urge:2",
        matchError: null,
        matchRetryCount: 0,
      },
      attempts: [
        {
          attemptNo: 1,
          result: "FAIL",
          errorCode: "CHANNEL_DOWN",
          errorMessage: "adapter missing",
          sentAt: "2026-11-18T23:00:30Z",
        },
        {
          attemptNo: 2,
          result: "SUCCESS",
          errorCode: null,
          errorMessage: null,
          sentAt: "2026-11-18T23:01:00Z",
        },
      ],
      readStatus: "READ",
      readAt: "2026-11-18T23:05:00Z",
    });
    await waitFor(() => {
      expect(screen.getByText("消息段")).toBeTruthy();
    });
    expect(screen.getByText("事件段（触发与匹配）")).toBeTruthy();
    expect(screen.getByText("已匹配")).toBeTruthy();
    expect(screen.getByText("sla-deadline-urge:2")).toBeTruthy();
    expect(screen.getByText("第 1 次")).toBeTruthy();
    expect(screen.getByText("第 2 次")).toBeTruthy();
    expect(screen.getByText("CHANNEL_DOWN")).toBeTruthy();
    expect(screen.getByText(/已读（2026-11-18T23:05:00Z）/)).toBeTruthy();
  });

  it("事件段缺位（事件行清理后归因 null）+ 无尝试链 + 非站内信无回执", async () => {
    renderDetail({
      message: auditMessage({ channelKey: "sms" }),
      event: null,
      attempts: [],
      readStatus: null,
      readAt: null,
    });
    await waitFor(() => {
      expect(screen.getByText("事件段缺位（事件行留存清理后归因 null）")).toBeTruthy();
    });
    expect(screen.getByText("无生效尝试")).toBeTruthy();
    expect(screen.getByText("非站内信渠道或无回执")).toBeTruthy();
  });

  it("匹配失败段呈现（matchError）", async () => {
    renderDetail({
      message: auditMessage(),
      event: {
        eventId: "evt-1",
        eventType: "workorder.deadline.urge",
        occurredAt: "2026-11-18T23:00:00Z",
        actorSnapshot: null,
        traceId: null,
        businessKey: null,
        formKey: null,
        taskId: null,
        status: "FAILED",
        matchResult: "TEMPLATE_MISSING",
        matchError: "template not found",
        matchRetryCount: 2,
      },
      attempts: [],
      readStatus: "UNREAD",
      readAt: null,
    });
    await waitFor(() => {
      expect(screen.getByText("匹配失败")).toBeTruthy();
    });
    expect(screen.getByText("TEMPLATE_MISSING")).toBeTruthy();
  });
});
