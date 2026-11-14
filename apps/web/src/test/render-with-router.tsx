// 路由化页面测试装配（TanStack Router 代码式路由——内存历史 + QueryClient 双 provider；
// 挂载表 = path → 节点，供断言跳转与占位隔离）。
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from "@tanstack/react-router";
import { render } from "@testing-library/react";
import type { ReactNode } from "react";

export function renderWithRouter(options: {
  initialPath: string;
  mounts: Record<string, ReactNode>;
}) {
  const rootRoute = createRootRoute({
    component: () => (
      <div>
        <Outlet />
      </div>
    ),
  });
  const routes = Object.entries(options.mounts).map(([path, node]) =>
    createRoute({
      getParentRoute: () => rootRoute,
      path,
      component: () => <>{node}</>,
    }),
  );
  const routeTree = rootRoute.addChildren(routes);
  const history = createMemoryHistory({ initialEntries: [options.initialPath] });
  const router = createRouter({ routeTree, history });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  );
  return { router };
}
