import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { CrewTreesPage } from "./crews-page";
import { CrewDetailPage } from "./crew-detail";

// 班组管理页测试（stubFetch 信封形桩）。覆盖：树清单渲染（crewCount）+ 树内层级
// （crew_parent_id 邻接组装）、新建班组树 kebab-case 前端拦截与 POST 载荷、
// 删除 40911 阻断回显、停用/启用状态变更。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const treeA = {
  tree: {
    id: 1,
    treeKey: "grid-a",
    name: "配网甲",
    description: "城区配网任务域",
    status: "ENABLED",
    versionNo: 2,
  },
  crewCount: 2,
};

const crewRoot = {
  orgId: 10,
  orgKey: "crew-a1",
  name: "城区一班",
  orgType: "CREW",
  parentId: null,
  path: "/company/crew-a1/",
  status: "ENABLED",
  leaderId: 3,
  leaderName: "李班组",
  crewTreeKey: "grid-a",
  crewParentId: null,
  sortOrder: 1,
  versionNo: 1,
};

const crewChild = {
  ...crewRoot,
  orgId: 11,
  orgKey: "crew-a2",
  name: "城区二班",
  path: "/company/crew-a2/",
  leaderName: null,
  crewParentId: 10,
  sortOrder: 1,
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

function renderPage(initialPath = "/admin/org/crews") {
  return renderWithRouter({
    initialPath,
    mounts: {
      "/admin/org/crews": page(<CrewTreesPage />),
      "/admin/org/crews/$treeKey": page(<CrewDetailPage />),
    },
  });
}

function stubTreeA(): void {
  stub.on("GET", /\/api\/crew-trees$/, () => envelope([treeA]));
  // 单树 GET（详情页数据源）须排在树清单前登记不被 $ 锚正则吞掉
  stub.on("GET", /\/api\/crew-trees\/grid-a$/, () => envelope(treeA.tree));
  stub.on("GET", /\/api\/crew-trees\/grid-a\/org-units/, () => envelope([crewRoot, crewChild]));
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  stubTreeA();
});

afterEach(() => {
  stub.restore();
});

describe("班组管理（/admin/org/crews）", () => {
  it("树清单渲染（treeKey/班组数/状态列）+ 行点击进详情路由", async () => {
    const { router } = renderPage();
    await waitFor(() => {
      expect(screen.getByText("配网甲")).toBeTruthy();
    });
    // DataTable 两列分体（名称 + treeKey mono）与班组数列
    expect(screen.getByText("grid-a")).toBeTruthy();
    expect(screen.getByText("2")).toBeTruthy();
    // 行点击 → /admin/org/crews/$treeKey 详情
    fireEvent.click(screen.getByText("配网甲").closest("tr")!);
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/org/crews/grid-a");
    });
  });

  it("班组树详情（.../$treeKey）：基本信息 + 树内班组层级（crew_parent_id 邻接组装）", async () => {
    renderPage("/admin/org/crews/grid-a");
    await waitFor(() => {
      expect(screen.getByText("树内班组（成员）")).toBeTruthy();
      // 树内班组取数真实发生
      expect(stub.calls.some((call) => /\/api\/crew-trees\/grid-a\/org-units/.test(call.url))).toBe(
        true,
      );
    });
    expect(screen.getByText("城区一班")).toBeTruthy();
    expect(screen.getByText("城区二班")).toBeTruthy();
    // 负责人装配呈现
    expect(screen.getByText(/李班组/)).toBeTruthy();
  });

  it("新建班组树：kebab-case 非法前端拦截（无请求）→ 合法值 POST 载荷 + 幂等头", async () => {
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("配网甲")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建班组树" }));
    fireEvent.change(await screen.findByPlaceholderText("grid-a"), {
      target: { value: "Bad Key" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "配网乙" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await screen.findByText(/tree_key 须为 kebab-case/);
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);

    fireEvent.change(screen.getByPlaceholderText("grid-a"), {
      target: { value: "grid-b" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/crew-trees$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ treeKey: "grid-b", name: "配网乙", description: null });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
  });

  it("删除 40911 阻断：错误信封回显（树内仍有班组）", async () => {
    stub.on("DELETE", /\/api\/crew-trees\/grid-a$/, () => ({
      status: 409,
      body: { code: 40911, message: "树内仍存在班组：crew-a1, crew-a2", traceId: "test" },
    }));
    renderPage("/admin/org/crews/grid-a");
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "删除" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.click(within(dialog).getByRole("button", { name: "确认" }));
    await waitFor(() => {
      const del = stub.calls.find(
        (call) => call.method === "DELETE" && /\/api\/crew-trees\/grid-a$/.test(call.url),
      );
      expect(del).toBeTruthy();
      // 阻断回显（role=alert）含业务码
      expect(screen.getByRole("alert").textContent).toContain("40911");
    });
  });

  it("停用 = 整树退出分派候选：PUT status 载荷（version CAS）+ 成功 toast", async () => {
    stub.on("PUT", /\/api\/crew-trees\/grid-a\/status$/, () =>
      envelope({ ...treeA.tree, status: "DISABLED", versionNo: 3 }),
    );
    renderPage("/admin/org/crews/grid-a");
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "停用" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "停用" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && /\/crew-trees\/grid-a\/status$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({ status: "DISABLED", version: 2 });
      expect(screen.getByRole("status").textContent).toContain("班组树已停用");
    });
  });
});
