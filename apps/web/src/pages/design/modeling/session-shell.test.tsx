// 业务建模入口页 + 会话壳组件测试（页签路由化批——stubFetch 只桩 fetch 层）。
// 覆盖：入口页头/树搜索过滤/E2E 命名空间隐藏；会话壳概览内容 + RouteTabs 页签导航（URL 化，
// 子路由经嵌套路由树挂载——与 C1 接线同构）；空会话自动进入搭建向导（R14-j）。
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from "@tanstack/react-router";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import type { ReactNode } from "react";
import { renderWithRouter } from "../../../test/render-with-router";
import { ModelingWorkbenchPage } from "./index";
import { ModelingTypeSessionPage } from "./type-session";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const treeNode = (typeCode: string, name: string, children: unknown[] = []) => ({
  typeCode,
  name,
  level: typeCode.endsWith("0000") ? 1 : 2,
  prefix: null,
  status: "ENABLED",
  children,
});

const treeFixture = [
  treeNode("2010000", "营帐", [
    treeNode("2010100", "装机", []),
    treeNode("e2e-wo-type", "E2E 类型", []),
  ]),
];

let stub: ReturnType<typeof stubFetch>;

function stubSession(formBound: boolean): void {
  stub.on("GET", /\/api\/wo-types\/tree/, () => envelope(treeFixture));
  stub.on("GET", /\/api\/wo-types\/2010100\/form/, () =>
    envelope(formBound ? { formKey: "device-change", name: "设备异动申请" } : null),
  );
  stub.on("GET", /\/api\/forms\/device-change$/, () =>
    envelope({ formKey: "device-change", schemaReady: true, currentVersion: 1 }),
  );
  stub.on("GET", /\/api\/forms\/device-change\/fields$/, () => envelope([]));
  stub.on("GET", /\/api\/forms\/device-change\/bindings$/, () => envelope([]));
  stub.on("GET", /\/api\/flow-forms\/device-change$/, () =>
    envelope({ summary: { formKey: "device-change", processDefKey: null }, readiness: [] }),
  );
}

/** 嵌套路由树装配（壳 + form/bindings/release/wizard 子路由——与 C1 接线同构；flow 页签挂
 * bpmn 画布不在纯前端测试范围，stub 替身） */
function mountSessionTree(initialPath: string) {
  const rootRoute = createRootRoute({
    component: () => (
      <div>
        <Outlet />
      </div>
    ),
  });
  const sessionRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: "/design/modeling/$typeCode",
    component: () => <ModelingTypeSessionPage />,
  });
  const stubTab = (label: string): ReactNode => <div>{label}</div>;
  const childSpec: readonly { path: string; label: string }[] = [
    { path: "form", label: "FORM_TAB_MOUNT" },
    { path: "flow", label: "FLOW_TAB_MOUNT" },
    { path: "bindings", label: "BINDINGS_TAB_MOUNT" },
    { path: "release", label: "RELEASE_TAB_MOUNT" },
    { path: "wizard", label: "WIZARD_TAB_MOUNT" },
  ];
  const children = childSpec.map((spec) =>
    createRoute({
      getParentRoute: () => sessionRoute,
      path: spec.path,
      component: () => stubTab(spec.label),
    }),
  );
  const routeTree = rootRoute.addChildren([sessionRoute.addChildren(children)]);
  const history = createMemoryHistory({ initialEntries: [initialPath] });
  const router = createRouter({ routeTree, history });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return { router };
}

describe("业务建模入口页（/design/modeling）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("页头 + 类型树渲染 + 树搜索过滤 + E2E 命名空间默认隐藏", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/wo-types\/tree/, () => envelope(treeFixture));
    renderWithRouter({
      initialPath: "/design/modeling",
      mounts: {
        "/design/modeling": <ModelingWorkbenchPage />,
        "/design/modeling/$typeCode": <div data-testid="session-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("装机")).toBeTruthy();
    });
    // E2E 命名空间默认隐藏
    expect(screen.queryByText("E2E 类型")).toBeNull();
    // 树搜索：命中子节点保留（父链随行），未命中清空
    fireEvent.change(screen.getByLabelText("搜索类型名称或编码"), { target: { value: "装机" } });
    await waitFor(() => {
      expect(screen.getByText("装机")).toBeTruthy();
    });
    fireEvent.change(screen.getByLabelText("搜索类型名称或编码"), { target: { value: "zzz" } });
    await waitFor(() => {
      expect(screen.queryByText("装机")).toBeNull();
    });
  });
});

describe("建模会话壳（/design/modeling/$typeCode）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("概览页签内容（类型卡 + 绑定总览）+ RouteTabs 页签导航进子路由", async () => {
    await initLocale();
    stub = stubFetch();
    stubSession(true);
    const { router } = mountSessionTree("/design/modeling/2010100");
    // 概览 = plain 路由内容（类型卡 + 绑定总览投影）
    await waitFor(() => {
      expect(screen.getByText("类型卡")).toBeTruthy();
    });
    expect(screen.getByText("绑定总览（只读）")).toBeTruthy();
    // 页签 = 子路由：点击 → URL 变化 + 子路由内容经 Outlet 挂载
    fireEvent.click(screen.getByRole("tab", { name: "表单画布" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/modeling/2010100/form");
    });
    await waitFor(() => {
      expect(screen.getByText("FORM_TAB_MOUNT")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("tab", { name: "发布" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/modeling/2010100/release");
      expect(screen.getByText("RELEASE_TAB_MOUNT")).toBeTruthy();
    });
    // 返回概览页签 → plain 内容回归
    fireEvent.click(screen.getByRole("tab", { name: "会话总览" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/modeling/2010100");
      expect(screen.getByText("类型卡")).toBeTruthy();
    });
  });

  it("空会话（未绑定表单）自动进入搭建向导（R14-j——仅一次）", async () => {
    await initLocale();
    stub = stubFetch();
    stubSession(false);
    const { router } = mountSessionTree("/design/modeling/2010100");
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/modeling/2010100/wizard");
    });
    // 向导子路由内容挂载（行动清单）
    await waitFor(() => {
      expect(screen.getByText("WIZARD_TAB_MOUNT")).toBeTruthy();
    });
  });
});
