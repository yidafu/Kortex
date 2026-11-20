import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { EscalationsListPage } from "./escalations-page";
import { EscalationEditorPage } from "./escalation-editor-page";

// 升级链页族测试（stubFetch 信封形桩）。覆盖：清单渲染 + 新建 POST 载荷（tiers ≥1 初始档），
// 编辑器档位增删（add/remove 数组行）、20 档上限前端拦截（第 20 档后「添加」替换为上限提示——
// 后端 42278 兜底）、编辑器保存 PUT 载荷（tiers + version CAS）与版本冲突 40955 回显。
// 错误码语义（SlaErrorCodes.kt 权威）：40954 = 创建键冲突 / 40955 = PUT·DELETE 乐观锁冲突。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const escalation = (overrides: Record<string, unknown> = {}) => ({
  escalationKey: "wo-critical-esc",
  name: "关键单升级链",
  enabled: true,
  tiers: [
    {
      triggerType: "TTO_BREACH",
      action: "REMIND",
      target: { type: "REGION_DISPATCH_CENTER" },
    },
  ],
  minGapMinutes: null,
  repeatIntervalMinutes: null,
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

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  // 顺序敏感：详情路由先登记（stubFetch 按 first-match）——清单路由锚定到无子路径
  stub.on("GET", /\/api\/escalation-policies\/wo-critical-esc$/, () => envelope(escalation()));
  stub.on("GET", /\/api\/escalation-policies$/, () => envelope([escalation()]));
});

afterEach(() => {
  stub.restore();
});

describe("升级链清单（/admin/sla/escalations）", () => {
  it("清单渲染 + 新建升级链 POST 载荷（首档默认行——tiers minItems 1）", async () => {
    stub.on("POST", /\/api\/escalation-policies$/, () => envelope(escalation()));
    renderWithRouter({
      initialPath: "/admin/sla/escalations",
      mounts: { "/admin/sla/escalations": page(<EscalationsListPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("wo-critical-esc")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建升级链" }));
    fireEvent.change(await screen.findByPlaceholderText("wo-critical-escalation"), {
      target: { value: "wo-critical-esc" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "关键单升级链" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/escalation-policies$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        escalationKey: "wo-critical-esc",
        name: "关键单升级链",
        enabled: true,
        tiers: [
          {
            triggerType: "TTO_BREACH",
            action: "REMIND",
            target: { type: "REGION_DISPATCH_CENTER" },
          },
        ],
      });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
  });
});

describe("升级链编辑器（/admin/sla/escalations/$escalationKey）", () => {
  function renderEditor() {
    renderWithRouter({
      initialPath: "/admin/sla/escalations/wo-critical-esc",
      mounts: {
        // 参数路由挂载（person-detail.test 先例——静态路径挂载 useParams 取不到段参数）
        "/admin/sla/escalations/$escalationKey": page(<EscalationEditorPage />),
      },
    });
  }

  it("档位增删：添加一档 → 2 行；行级编辑动作键；删除回落 1 行；保存 PUT 载荷（tiers 数组 + version CAS）", async () => {
    stub.on("PUT", /\/api\/escalation-policies\/wo-critical-esc$/, () => envelope(escalation()));
    renderEditor();
    await waitFor(() => {
      expect(screen.getByText(/升级链编辑器：wo-critical-esc/)).toBeTruthy();
    });
    // 添加一档（2 行）+ 行级编辑第 2 档动作键（TanStack tiers[${index}] 行字段）
    fireEvent.click(screen.getByRole("button", { name: "＋ 添加档位" }));
    await waitFor(() => {
      expect(screen.getByText("第 2 档")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("textbox", { name: "第 2 档 动作键" }), {
      target: { value: "AUTO_ASSIGN" },
    });
    // 保存 PUT：2 档载荷 + version 乐观锁
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) =>
          call.method === "PUT" && /\/api\/escalation-policies\/wo-critical-esc$/.test(call.url),
      );
      expect(put).toBeTruthy();
      const body = put?.body as Record<string, unknown>;
      expect(body.version).toBe(3);
      expect(body.escalationKey).toBe("wo-critical-esc");
      const tiers = body.tiers as Array<Record<string, unknown>>;
      expect(tiers).toHaveLength(2);
      expect(tiers[1]).toMatchObject({
        triggerType: "TTO_BREACH",
        action: "AUTO_ASSIGN",
        target: { type: "REGION_DISPATCH_CENTER" },
      });
    });
    // 删除第 2 档 → 回落 1 行
    const removeButtons = screen.getAllByRole("button", { name: "删除" });
    expect(removeButtons).toHaveLength(2);
    fireEvent.click(removeButtons[1]!);
    await waitFor(() => {
      expect(screen.queryByText("第 2 档")).toBeNull();
    });
    const removed = screen.getAllByRole("button", { name: "删除" });
    expect(removed).toHaveLength(1);
    expect((removed[0] as HTMLButtonElement).disabled).toBe(true);
  });

  it("20 档上限前端拦截：第 20 档后「添加」替换为上限提示（42278 前端同口径）", async () => {
    renderEditor();
    await waitFor(() => {
      expect(screen.getByText(/升级链编辑器：wo-critical-esc/)).toBeTruthy();
    });
    for (let i = 0; i < 19; i += 1) {
      fireEvent.click(screen.getByRole("button", { name: "＋ 添加档位" }));
    }
    await waitFor(() => {
      expect(screen.getByText("第 20 档")).toBeTruthy();
    });
    expect(screen.queryByRole("button", { name: "＋ 添加档位" })).toBeNull();
    expect(screen.getByText("已达 20 档上限（42278）")).toBeTruthy();
  });

  it("保存 CAS：版本冲突 40955 页内回显（PUT 载荷仍整视图 + version）", async () => {
    stub.on("PUT", /\/api\/escalation-policies\/wo-critical-esc$/, () => ({
      status: 409,
      body: { code: 40955, message: "ESCALATION_POLICY_VERSION_CONFLICT", traceId: "test" },
    }));
    renderEditor();
    await waitFor(() => {
      expect(screen.getByText(/升级链编辑器：wo-critical-esc/)).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) =>
          call.method === "PUT" && /\/api\/escalation-policies\/wo-critical-esc$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({ version: 3 });
      expect(screen.getByText("升级链已被他处修改，请刷新重试（40955）")).toBeTruthy();
    });
  });
});
