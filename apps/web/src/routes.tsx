import { createRootRoute, createRoute, lazyRouteComponent, Outlet } from "@tanstack/react-router";
import { AppShell } from "./components/app-shell";

// 路由代码式集中（单点路由表——架构规则 8）；路由级代码分割经 lazyRouteComponent 动态拉取。
// 文件式路由（Router 插件生成 routeTree）迁移随页面量增长再评估（承原仓立场）。
const rootRoute = createRootRoute({
  component: () => (
    <AppShell>
      <Outlet />
    </AppShell>
  ),
});

const homeRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/",
  component: lazyRouteComponent(() => import("./pages/home"), "HomePage"),
});

const tablesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/tables",
  component: lazyRouteComponent(() => import("./pages/design/tables"), "TablesModelingPage"),
});

const modelingRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/modeling",
  component: lazyRouteComponent(() => import("./pages/design/modeling"), "ModelingWorkbenchPage"),
});

const modelingTypeRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/modeling/$typeCode",
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/type-session"),
    "ModelingTypeSessionPage",
  ),
});

const formsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/forms",
  component: lazyRouteComponent(() => import("./pages/design/forms"), "FormsListPage"),
});

const formDesignerRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/forms/$formKey",
  component: lazyRouteComponent(() => import("./pages/design/forms/$formKey"), "FormDesignerPage"),
});

const formPreviewRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/forms/$formKey/preview",
  component: lazyRouteComponent(
    () => import("./pages/design/forms/$formKey/preview"),
    "FormPreviewFillPage",
  ),
});

export const routeTree = rootRoute.addChildren([
  homeRoute,
  tablesRoute,
  modelingRoute,
  modelingTypeRoute,
  formsRoute,
  formDesignerRoute,
  formPreviewRoute,
]);
