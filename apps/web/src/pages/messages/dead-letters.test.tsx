import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { DeadLettersPage, ensureDeadLettersStrings } from "./dead-letters-page";
import { ensureMessagesStrings } from "./strings";

// 死信管理页测试（/admin/messages/dead-letters——W5 批自 outbox 迁出的死信段扩为整页）。
// 覆盖：列表渲染 + 处置状态筛选下推 + 关键词本地过滤 + 重发（幂等头 + 成功 toast + 40973 回显）
// + 丢弃（Dialog 确认）+ CSV 导出（text/csv 直下载旁路信封）+ E2E 数据卫生 + 已处置行无操作位。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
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
  ensureDeadLettersStrings();
  clearToasts();
  stub = stubFetch();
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

describe("死信管理（/admin/messages/dead-letters）", () => {
  function renderDeadLetters(initialPath = "/admin/messages/dead-letters") {
    return renderWithRouter({
      initialPath,
      mounts: { "/admin/messages/dead-letters": page(<DeadLettersPage />) },
    });
  }

  it("列表渲染：主题/渠道/目标/失败原因/状态 Tag/时间 + 未处置行操作位", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({ items: [deadLetter()], total: 1 }),
    );
    renderDeadLetters();
    await waitFor(() => {
      expect(screen.getByText("催办：告警工单")).toBeTruthy();
    });
    expect(screen.getByText("in-site")).toBeTruthy();
    expect(screen.getByText("wang-wei")).toBeTruthy();
    expect(screen.getByText(/CHANNEL_DOWN/)).toBeTruthy();
    // 状态 Tag（处置状态下拉 option 同名——getAllByText 避歧义）
    expect(screen.getAllByText("未处置").length).toBe(2);
    expect(screen.getByText("重试 8 次后死亡")).toBeTruthy();
    expect(screen.getByText("2026-11-18 23:30")).toBeTruthy();
    expect(screen.getByRole("button", { name: "重发" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "丢弃" })).toBeTruthy();
    // 页头 desc 与分页条同文案（Pagination 内置「共 N 条」）
    expect(screen.getAllByText("共 1 条").length).toBe(2);
  });

  it("已处置行（RESENT/DISCARDED）无操作位", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({
        items: [
          deadLetter({
            id: 8,
            handleStatus: "RESENT",
            handledBy: "li-si",
            handleTime: "2026-11-19T09:00:00Z",
          }),
          deadLetter({ id: 9, handleStatus: "DISCARDED" }),
        ],
        total: 2,
      }),
    );
    renderDeadLetters();
    await waitFor(() => {
      expect(screen.getAllByText("已重发").length).toBe(2);
    });
    expect(screen.getAllByText("已丢弃").length).toBe(2);
    expect(screen.getByText("处置人 li-si · 2026-11-19 09:00")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "重发" })).toBeNull();
  });

  it("处置状态筛选下推契约参数（handleStatus）", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () => envelope({ items: [], total: 0 }));
    renderDeadLetters();
    // 路由化挂载初帧异步就绪——findByRole 等首帧
    fireEvent.change(await screen.findByRole("combobox", { name: "处置状态" }), {
      target: { value: "RESENT" },
    });
    fireEvent.click(await screen.findByRole("button", { name: "查询" }));
    await waitFor(() => {
      const call = stub.calls
        .filter((item) => item.method === "GET" && item.url.includes("/api/message/dead-letters"))
        .filter((item) => !item.url.includes("export"))
        .at(-1);
      expect(call?.url).toContain("handleStatus=RESENT");
    });
  });

  it("关键词本地过滤（命中主题/渠道/接收人）", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({
        items: [deadLetter(), deadLetter({ id: 8, title: "通知：热线工单", recipientId: "li-si" })],
        total: 2,
      }),
    );
    renderDeadLetters();
    await waitFor(() => {
      expect(screen.getByText("催办：告警工单")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("textbox", { name: /关键词/ }), {
      target: { value: "li-si" },
    });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      expect(screen.queryByText("催办：告警工单")).toBeNull();
      expect(screen.getByText("通知：热线工单")).toBeTruthy();
    });
  });

  it("E2E 命名空间默认隐藏", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({
        items: [deadLetter(), deadLetter({ id: 8, title: "e2e 死信", ruleKey: "e2e-rule" })],
        total: 2,
      }),
    );
    renderDeadLetters();
    await waitFor(() => {
      expect(screen.getByText("催办：告警工单")).toBeTruthy();
    });
    expect(screen.queryByText("e2e 死信")).toBeNull();
  });

  it("重发：POST resend（幂等头）+ 成功 toast（复位消息行 id 回显）", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({ items: [deadLetter()], total: 1 }),
    );
    stub.on("POST", /\/api\/message\/dead-letters\/7\/resend$/, () => envelope(11));
    renderDeadLetters();
    fireEvent.click(await screen.findByRole("button", { name: "重发" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/resend"));
      expect(post).toBeTruthy();
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      expect(screen.getByRole("status").textContent).toContain("复位消息行 11");
    });
  });

  it("重发前置不满足 40973 → 错误横幅回显", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({ items: [deadLetter()], total: 1 }),
    );
    stub.on("POST", /\/api\/message\/dead-letters\/7\/resend$/, () => ({
      status: 409,
      body: { code: 40973, message: "DEAD_LETTER_PREREQUISITE", traceId: "test" },
    }));
    renderDeadLetters();
    fireEvent.click(await screen.findByRole("button", { name: "重发" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("40973");
    });
  });

  it("丢弃：确认弹框 + POST discard + 成功 toast", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({ items: [deadLetter()], total: 1 }),
    );
    stub.on("POST", /\/api\/message\/dead-letters\/7\/discard$/, () => envelope(true));
    renderDeadLetters();
    fireEvent.click(await screen.findByRole("button", { name: "丢弃" }));
    // 确认弹框文案（UNHANDLED → DISCARDED 不可逆）
    expect(screen.getByText(/UNHANDLED → DISCARDED 不可逆/)).toBeTruthy();
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/discard"));
      expect(post).toBeTruthy();
      expect(screen.getByRole("status").textContent).toContain("已丢弃");
    });
  });

  it("CSV 导出：raw fetch 直下载（handleStatus 下推 + text/csv 体）", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({ items: [deadLetter()], total: 1 }),
    );
    stub.on("GET", /\/api\/message\/dead-letters\/export/, () => ({
      status: 200,
      body: "id,message_id\r\n7,11\r\n",
      headers: { "content-type": "text/csv" },
    }));
    // URL status 筛选 → 导出旁路信封同样下推 handleStatus
    renderDeadLetters("/admin/messages/dead-letters?status=UNHANDLED");
    fireEvent.click(await screen.findByRole("button", { name: "导出 CSV" }));
    await waitFor(() => {
      const get = stub.calls.find((call) => call.url.includes("/export"));
      expect(get).toBeTruthy();
      expect(get?.url).toContain("handleStatus=UNHANDLED");
    });
  });

  it("URL 分页切片（?page=2&size=1 → 第二页单行）", async () => {
    stub.on("GET", /\/api\/message\/dead-letters(\?|$)/, () =>
      envelope({
        items: [deadLetter(), deadLetter({ id: 8, title: "第二行" })],
        total: 2,
      }),
    );
    const { router } = renderDeadLetters("/admin/messages/dead-letters?page=2&size=1");
    await waitFor(() => {
      expect(screen.getByText("第二行")).toBeTruthy();
    });
    expect(screen.queryByText("催办：告警工单")).toBeNull();
    expect(router.state.location.pathname).toBe("/admin/messages/dead-letters");
  });
});
