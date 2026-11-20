import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { PeopleListPage } from "./people-page";

// 人员清单页测试（stubFetch 信封形桩）。覆盖：清单列渲染 + 服务端分页翻页真实请求
// （page=2 + Page 载体 total）、状态筛选 filter DSL 透传（status:eq:LEAVE）、
// 新增人员 POST 载荷（恒 ACTIVE 无 status 字段 + 幂等头）与 username 重复 42201 回显、
// orgId 深链 filter 追加（orgId:eq:）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const person = (overrides: Record<string, unknown> = {}) => ({
  id: 1,
  username: "wang-wei",
  employeeNo: "E1001",
  name: "王伟",
  status: "ACTIVE",
  superiorId: null,
  homeRegionKey: null,
  serviceRegionKeys: ["region-a"],
  mobile: "13800000001",
  email: null,
  extJson: null,
  versionNo: 2,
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

function renderPage(initialPath = "/admin/org/people") {
  return renderWithRouter({
    initialPath,
    mounts: { "/admin/org/people": page(<PeopleListPage />) },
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

describe("人员清单（/admin/org/people）", () => {
  it("清单列渲染 + 服务端分页翻页真实请求（page=2）", async () => {
    stub.on("GET", /\/api\/persons\?/, (url) => {
      const pageNum = Number(new URL(url).searchParams.get("page") ?? "1");
      const rows =
        pageNum === 1
          ? [person()]
          : [person({ id: 2, username: "li-na", name: "李娜", employeeNo: null })];
      return envelope({ items: rows, page: pageNum, size: 20, total: 21, totalPages: 2 });
    });
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("王伟")).toBeTruthy();
    });
    expect(screen.getByText("wang-wei")).toBeTruthy();
    expect(screen.getByText("E1001")).toBeTruthy();
    // 状态 Tag 与筛选下拉项同文案——计数断言（行内 Tag + option 至少 1 处）
    expect(screen.getAllByText("在职").length).toBeGreaterThan(0);
    expect(screen.getByText("共 21 条")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("李娜")).toBeTruthy();
    });
    const page2 = stub.calls
      .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
      .at(-1);
    expect(page2?.url).toContain("page=2");
  });

  it("状态筛选 filter DSL 透传（status:eq:LEAVE）+ 关键词 name:contains", async () => {
    stub.on("GET", /\/api\/persons\?/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("暂无人员")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("combobox", { name: "状态筛选" }), {
      target: { value: "LEAVE" },
    });
    await waitFor(() => {
      const last = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
        .at(-1);
      expect(last?.url).toContain("filter=status%3Aeq%3ALEAVE");
    });
    fireEvent.change(screen.getByRole("textbox", { name: "姓名关键词" }), {
      target: { value: "王" },
    });
    await waitFor(() => {
      const last = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
        .at(-1);
      expect(last?.url).toContain("status%3Aeq%3ALEAVE");
      expect(last?.url).toContain("name%3Acontains%3A");
    });
  });

  it("orgId 深链：filter 追加 orgId:eq:{id}（组织架构页在册人员口径）", async () => {
    stub.on("GET", /\/api\/persons\?/, () =>
      envelope({ items: [person()], page: 1, size: 20, total: 1, totalPages: 1 }),
    );
    renderPage("/admin/org/people?orgId=10");
    await waitFor(() => {
      expect(screen.getByText("王伟")).toBeTruthy();
    });
    const first = stub.calls
      .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
      .at(0);
    expect(decodeURIComponent(first?.url ?? "")).toContain("orgId:eq:10");
  });

  it("新增人员：POST 载荷（无 status 字段——恒 ACTIVE）+ 重复 username 42201 回显", async () => {
    stub.on("GET", /\/api\/persons\?/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    stub.on("POST", /\/api\/persons$/, () => ({
      status: 422,
      body: {
        code: 42201,
        message: "username 已存在：wang-wei",
        data: [{ field: "username", message: "已存在" }],
        traceId: "test",
      },
    }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("暂无人员")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新增人员" }));
    fireEvent.change(await screen.findByPlaceholderText("wang-wei"), {
      target: { value: "wang-wei" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "姓名" }), {
      target: { value: "王伟" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/persons$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        username: "wang-wei",
        name: "王伟",
        employeeNo: null,
        serviceRegionKeys: [],
      });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      // 错误信封回显：弹框内 errText 形态（消息 + 五位码）
      const dialog = screen.getByRole("dialog");
      expect(within(dialog).getByText(/username 已存在：wang-wei（42201）/)).toBeTruthy();
    });
  });
});
