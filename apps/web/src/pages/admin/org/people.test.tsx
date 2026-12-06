import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { PeopleListPage } from "./people-page";
import { PersonCreatePage } from "./person-create";

// 人员清单页族测试（stubFetch 信封形桩）。覆盖：清单列渲染 + 服务端分页翻页真实请求
// （page=2 + Page 载体 total）、FilterBar applied 分离（状态即选即查；关键词/组织 = 查询落参）
// 的 filter DSL 透传（status:eq:LEAVE / name:contains / orgId:eq）、orgId 深链、
// 新建人员升页（基本信息 + 组织归属 + 角色一次录入：POST /persons → PUT org-relations →
// PUT roles；42201 页内回显）。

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

const orgUnit = {
  id: 1,
  orgKey: "group",
  name: "宏图集团",
  orgType: "GROUP",
  parentId: null,
  path: "/group/",
  crewTreeKey: null,
  crewParentId: null,
  sortOrder: 1,
  status: "ENABLED",
  dispatchCenterActor: null,
  departureHandoverPolicy: "PROMPT_MANUAL",
  leaderId: null,
  leaderName: null,
  crewGroupRosterEnabled: true,
  versionNo: 1,
};

const role = {
  id: 5,
  roleKey: "dispatcher",
  name: "调度员",
  description: null,
  status: "ENABLED",
};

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
    mounts: {
      "/admin/org/people": page(<PeopleListPage />),
      "/admin/org/people/new": page(<PersonCreatePage />),
    },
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
    // PageHeader 集合统计 + Pagination 条数两处同文
    expect(screen.getAllByText("共 21 条").length).toBe(2);
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("李娜")).toBeTruthy();
    });
    const page2 = stub.calls
      .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
      .at(-1);
    expect(page2?.url).toContain("page=2");
  });

  it("FilterBar applied 分离：状态即选即查（status:eq:LEAVE）；关键词点「查询」落 name:contains", async () => {
    stub.on("GET", /\/api\/persons\?/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    const { router } = renderPage();
    await waitFor(() => {
      expect(screen.getByText("暂无人员")).toBeTruthy();
    });
    // 状态 = 离散值即选即查（URL 同步）
    fireEvent.change(screen.getByRole("combobox", { name: "状态筛选" }), {
      target: { value: "LEAVE" },
    });
    await waitFor(() => {
      const last = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
        .at(-1);
      expect(last?.url).toContain("filter=status%3Aeq%3ALEAVE");
      expect(router.state.location.search).toMatchObject({ status: "LEAVE" });
    });
    // 关键词 = 草稿态，点「查询」才落参（FilterBar applied 分离）
    fireEvent.change(screen.getByRole("textbox", { name: "姓名关键词" }), {
      target: { value: "王" },
    });
    expect(
      stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
        .at(-1)
        ?.url.includes("name%3Acontains%3A"),
    ).toBe(false);
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const last = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/persons?"))
        .at(-1);
      expect(last?.url).toContain("status%3Aeq%3ALEAVE");
      expect(last?.url).toContain("name%3Acontains%3A");
    });
  });

  it("orgId 深链：filter 追加 orgId:eq:{id}（组织详情页在册人员口径）", async () => {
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

  it("新增人员升页：POST 载荷（无 status 字段——恒 ACTIVE）+ 重复 username 42201 页内回显", async () => {
    stub.on("POST", /\/api\/persons$/, () => ({
      status: 422,
      body: {
        code: 42201,
        message: "username 已存在：wang-wei",
        data: [{ field: "username", message: "已存在" }],
        traceId: "test",
      },
    }));
    renderPage("/admin/org/people/new");
    await screen.findByPlaceholderText("wang-wei");
    fireEvent.change(screen.getByPlaceholderText("wang-wei"), {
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
      // 错误页内回显（role=alert）——弹框升页后不再有 dialog 载体
      expect(screen.getByRole("alert").textContent).toContain("username 已存在：wang-wei（42201）");
    });
    // 创建失败不跳转（未选组织/角色 → 无 PUT 跟进）
    expect(stub.calls.some((call) => call.url.includes("/org-relations"))).toBe(false);
  });

  it("一次录入：POST /persons → PUT org-relations（主属）→ PUT roles → 回清单", async () => {
    stub.on("GET", /\/api\/org-units\/tree/, () => envelope([orgUnit]));
    stub.on("GET", /\/api\/roles\?/, () =>
      envelope({ items: [role], page: 1, size: 200, total: 1, totalPages: 1 }),
    );
    stub.on("POST", /\/api\/persons$/, () => envelope(person()));
    stub.on("PUT", /\/api\/persons\/1\/org-relations$/, () => ({
      status: 200,
      body: { code: 0, message: "OK", data: null, traceId: "test" },
    }));
    stub.on("PUT", /\/api\/persons\/1\/roles$/, () => ({
      status: 200,
      body: { code: 0, message: "OK", data: null, traceId: "test" },
    }));
    renderPage("/admin/org/people/new");
    await screen.findByPlaceholderText("wang-wei");
    fireEvent.change(screen.getByPlaceholderText("wang-wei"), {
      target: { value: "zhang-san" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "姓名" }), {
      target: { value: "张三" },
    });
    // 组织归属：点树中组织循环设主属
    fireEvent.click(await screen.findByRole("button", { name: "宏图集团" }));
    await waitFor(() => {
      expect(screen.getByText(/#1 · 主属/)).toBeTruthy();
    });
    // 角色：勾选调度员
    fireEvent.click(await screen.findByRole("checkbox"));
    // 一次录入三段 section 呈现（提交成功即跳清单——断言在提交前；「组织归属」多处同名取 getAll）
    expect(screen.getAllByText(/组织归属/).length).toBeGreaterThan(0);
    expect(screen.getByText(/角色（可多选）/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/persons$/.test(call.url),
      );
      expect(post?.body).toMatchObject({ username: "zhang-san", name: "张三" });
    });
    await waitFor(() => {
      const rel = stub.calls.find(
        (call) => call.method === "PUT" && call.url.includes("/org-relations"),
      );
      expect(rel?.body).toMatchObject({ relations: [{ orgId: 1, relType: "PRIMARY" }] });
      const rolesPut = stub.calls.find(
        (call) => call.method === "PUT" && /\/persons\/1\/roles$/.test(call.url),
      );
      expect(rolesPut?.body).toMatchObject({ roleIds: [5] });
    });
  });
});
