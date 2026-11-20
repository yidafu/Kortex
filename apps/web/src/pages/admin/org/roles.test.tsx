import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { RolesPage } from "./roles-page";

// 角色管理页测试（stubFetch 信封形桩）。覆盖：清单渲染 + 服务端分页、新建角色
// POST 载荷（无 status 字段——create 忽略入参 + 幂等头）与 role_key 重复 42201 回显、
// 编辑弹框 role_key 不可改（禁输）+ status 有值才变更 PUT 载荷。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const role = (overrides: Record<string, unknown> = {}) => ({
  id: 1,
  roleKey: "dispatcher",
  name: "调度员",
  description: "工单分派角色",
  status: "ENABLED",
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
    initialPath: "/admin/org/roles",
    mounts: { "/admin/org/roles": page(<RolesPage />) },
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  stub.on("GET", /\/api\/roles\?/, () =>
    envelope({ items: [role()], page: 1, size: 20, total: 1, totalPages: 1 }),
  );
});

afterEach(() => {
  stub.restore();
});

describe("角色管理（/admin/org/roles）", () => {
  it("清单渲染（role_key/名称/描述/状态）", async () => {
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dispatcher")).toBeTruthy();
    });
    expect(screen.getByText("调度员")).toBeTruthy();
    expect(screen.getByText("工单分派角色")).toBeTruthy();
    expect(screen.getAllByText("启用").length).toBeGreaterThan(0);
  });

  it("新建角色：POST 载荷（无 status 字段——create 忽略入参）+ 幂等头；重复 42201 回显", async () => {
    stub.on("POST", /\/api\/roles$/, () => ({
      status: 422,
      body: { code: 42201, message: "role_key 已存在：dispatcher", traceId: "test" },
    }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dispatcher")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建角色" }));
    fireEvent.change(await screen.findByPlaceholderText("dispatcher"), {
      target: { value: "dispatcher" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "调度员" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/roles$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ roleKey: "dispatcher", name: "调度员" });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      // create 忽略 status 入参——请求体不含 status 键
      expect(post?.body && typeof post.body === "object" && "status" in post.body).toBe(false);
      // UQ 冲突回显：弹框内 errText 形态（消息 + 五位码）
      const dialog = screen.getByRole("dialog");
      expect(within(dialog).getByText(/role_key 已存在：dispatcher（42201）/)).toBeTruthy();
    });
  });

  it("编辑角色：role_key 禁输（创建后不可改）+ status 变更 PUT 载荷", async () => {
    stub.on("PUT", /\/api\/roles\/1$/, () =>
      envelope(role({ status: "DISABLED", description: "工单分派角色" })),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dispatcher")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "编辑" }));
    await waitFor(() => {
      expect(screen.getByText(/编辑角色：dispatcher/)).toBeTruthy();
    });
    const keyInput = screen.getByRole("textbox", { name: "role_key" }) as HTMLInputElement;
    expect(keyInput.value).toBe("dispatcher");
    expect(keyInput.disabled).toBe(true);
    fireEvent.change(screen.getByRole("combobox", { name: "状态（update 有值才变更）" }), {
      target: { value: "DISABLED" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && /\/api\/roles\/1$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({
        roleKey: "dispatcher",
        name: "调度员",
        status: "DISABLED",
      });
      expect(screen.getByRole("status").textContent).toContain("角色已保存");
    });
  });
});
