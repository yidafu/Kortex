import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { OrgAdminPage } from "./index";

// 组织架构页测试（stubFetch 信封形桩 + renderWithRouter 内存路由——后端 W0–W3 已就绪，
// 组件测试只桩 fetch 层消费契约）。覆盖：懒加载树渲染与选中详情、新建子组织 POST 载荷
// （层级矩阵默认类型 + 幂等头）、移动子树 42210 错误回显（弹框内 errText）、停用 40910
// 阻断 → blocking-items 同源清单呈现。
// 点击一律走 fireEvent（act 包装同步刷帧——原生 .click() 异步批处理会读不到即时状态）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const orgUnit = (overrides: Record<string, unknown> = {}) => ({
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
  versionNo: 3,
  ...overrides,
});

/** 根层 = 集团；集团子层 = 信息部（DEPT） */
const rootLayer = () => [orgUnit()];
const infoDept = orgUnit({
  id: 2,
  orgKey: "info",
  name: "信息部",
  orgType: "DEPT",
  parentId: 1,
  path: "/group/info/",
  sortOrder: 1,
  versionNo: 5,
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
    initialPath: "/admin/org",
    mounts: { "/admin/org": page(<OrgAdminPage />) },
  });
}

function stubTree(): void {
  stub.on("GET", /\/api\/org-units\/tree/, (url) => {
    const parentId = new URL(url).searchParams.get("parentId");
    return envelope(parentId === null ? rootLayer() : [infoDept]);
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  stubTree();
});

afterEach(() => {
  stub.restore();
});

describe("组织架构（/admin/org）", () => {
  it("懒加载树渲染（根层）+ 选中节点详情六字段呈现", async () => {
    stub.on("GET", /\/api\/org-units\/1$/, () => envelope(orgUnit()));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("宏图集团")).toBeTruthy();
    });
    // 详情区初始空态
    expect(screen.getByText("左侧选择组织单元查看详情与操作")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "宏图集团" }));
    await waitFor(() => {
      expect(screen.getByText("/group/")).toBeTruthy();
    });
    expect(screen.getByText("PROMPT_MANUAL")).toBeTruthy();
    // 详情取数真实发生
    expect(stub.calls.some((call) => /\/api\/org-units\/1$/.test(call.url))).toBe(true);
  });

  it("展开子层真实请求（parentId 懒加载）+ 子节点选中", async () => {
    stub.on("GET", /\/api\/org-units\/2$/, () => envelope(infoDept));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("宏图集团")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "宏图集团 展开" }));
    await waitFor(() => {
      expect(
        stub.calls.some((call) => call.method === "GET" && call.url.includes("parentId=1")),
      ).toBe(true);
      expect(screen.getByRole("button", { name: "信息部" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "信息部" }));
    await waitFor(() => {
      expect(screen.getByText("/group/info/")).toBeTruthy();
    });
  });

  it("新建子组织 POST 载荷（parentId/层级矩阵默认类型 + 幂等头）", async () => {
    stub.on("GET", /\/api\/org-units\/1$/, () => envelope(orgUnit()));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("宏图集团")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "宏图集团" }));
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "新建子组织" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建子组织" }));
    fireEvent.change(await screen.findByPlaceholderText("hq-rd-center"), {
      target: { value: "group-sub" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "集团直属组" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/org-units$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        orgKey: "group-sub",
        name: "集团直属组",
        orgType: "GROUP",
        parentId: 1,
        sortOrder: 0,
        departureHandoverPolicy: "PROMPT_MANUAL",
        crewGroupRosterEnabled: true,
      });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
  });

  it("移动子树：候选 = 已加载层去自身/子孙；后端 42210 错误回显弹框", async () => {
    stub.on("GET", /\/api\/org-units\/2$/, () => envelope(infoDept));
    stub.on("POST", /\/api\/org-units\/2\/move$/, () => ({
      status: 422,
      body: { code: 42210, message: "不可移动到自身子孙节点下", traceId: "test" },
    }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("宏图集团")).toBeTruthy();
    });
    // 展开子层使信息部入树 → 选中信息部
    fireEvent.click(screen.getByRole("button", { name: "宏图集团 展开" }));
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "信息部" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "信息部" }));
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "移动子树" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "移动子树" }));
    await waitFor(() => {
      expect(screen.getByText(/移动子树：信息部/)).toBeTruthy();
    });
    // 候选含集团（非自身子孙）；不含信息部自身
    const dialog = screen.getByRole("dialog");
    const combo = within(dialog).getByRole("combobox", { name: "目标父组织" });
    const optionLabels = Array.from(combo.querySelectorAll("option")).map((o) => o.textContent);
    expect(optionLabels.join("|")).toContain("集团");
    expect(optionLabels.join("|")).not.toContain("信息部");
    // 移到根层（占位空值 = targetParentId null——当前父 1 → 变更成立）
    fireEvent.change(combo, { target: { value: "" } });
    fireEvent.click(within(dialog).getByRole("button", { name: "移动子树" }));
    await waitFor(() => {
      const move = stub.calls.find(
        (call) => call.method === "POST" && /\/org-units\/2\/move$/.test(call.url),
      );
      expect(move).toBeTruthy();
      expect(move?.body).toMatchObject({ version: 5, targetParentId: null });
      // 错误信封回显：弹框内 errText 形态（消息 + 五位码）
      expect(within(dialog).getByText(/不可移动到自身子孙节点下（42210）/)).toBeTruthy();
    });
  });

  it("停用 40910 阻断：错误回显 + blocking-items 同源清单（未离职人员/启用中子组织）", async () => {
    stub.on("GET", /\/api\/org-units\/1$/, () =>
      envelope(orgUnit({ id: 1, path: "/group/", versionNo: 3 })),
    );
    stub.on("POST", /\/api\/org-units\/1\/disable$/, () => ({
      status: 409,
      body: { code: 40910, message: "在册人员（未离职）或启用中子组织非零", traceId: "test" },
    }));
    stub.on("GET", /\/api\/org-units\/1\/blocking-items$/, () =>
      envelope({
        persons: [{ personId: 9, username: "wang-wei", name: "王伟", status: "ACTIVE" }],
        enabledSubOrgs: [{ orgId: 2, orgKey: "info", name: "信息部", orgType: "DEPT" }],
      }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("宏图集团")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "宏图集团" }));
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "停用" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "停用" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/org-units\/1\/disable$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ status: "DISABLED", version: 3 });
      // 40910 阻断回显（role=alert）+ 同源清单呈现
      expect(screen.getByRole("alert").textContent).toContain("40910");
      expect(screen.getByText("停用被阻断（40910）——阻断项清单：")).toBeTruthy();
      expect(screen.getByText("未离职人员（1）")).toBeTruthy();
      expect(screen.getByText(/王伟（wang-wei \/ ACTIVE）/)).toBeTruthy();
      expect(screen.getByText("启用中子组织（1）")).toBeTruthy();
      expect(screen.getByText(/信息部（info）/)).toBeTruthy();
      // 清单来自 blocking-items 真实请求
      expect(stub.calls.some((call) => /\/api\/org-units\/1\/blocking-items$/.test(call.url))).toBe(
        true,
      );
    });
  });
});
