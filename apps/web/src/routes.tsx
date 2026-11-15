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

// 管理分区（一期首项：字典与工单类型管理——C6 挂账清偿；组织与人员随二期）
const adminDictsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/dicts",
  component: lazyRouteComponent(() => import("./pages/admin/meta"), "AdminMetaPage"),
});

// 分派器目录（2026-11-15 自「分派器与网格资产」拆出独立页——分派管理面六入口首项；清单只读 + 启停）
const adminDispatchersRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/dispatch/dispatchers",
  component: lazyRouteComponent(
    () => import("./pages/admin/dispatch/dispatchers"),
    "DispatcherCatalogPage",
  ),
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

// 流程表单工作台（R15——清单 P1 主入口 + 七步硬锁工作台，流程表单设计核心设计 §11.1/§11.2）
const flowFormsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/flow-forms",
  component: lazyRouteComponent(() => import("./pages/design/flow-forms"), "FlowFormsListPage"),
});

const flowFormWorkbenchRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/flow-forms/$formKey",
  component: lazyRouteComponent(
    () => import("./pages/design/flow-forms/$formKey"),
    "FlowFormWorkbenchPage",
  ),
});

// 工作台分区（切片 C8：WB3 创建向导两步页 + WB4 数据查询页；orders 列表/详情 = WB5 二期，
// 详情仅占位路由承接向导成功跳转）
const workbenchLaunchRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/workbench/launch",
  component: lazyRouteComponent(() => import("./pages/workbench/launch"), "WorkbenchLaunchPage"),
});

const workbenchLaunchFormRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/workbench/launch/$formKey",
  validateSearch: (search: Record<string, unknown>): { typeCode?: string; typeName?: string } => ({
    typeCode: typeof search.typeCode === "string" ? search.typeCode : undefined,
    typeName: typeof search.typeName === "string" ? search.typeName : undefined,
  }),
  component: lazyRouteComponent(
    () => import("./pages/workbench/launch/$formKey"),
    "WorkbenchLaunchFormPage",
  ),
});

const workbenchDataQueryRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/workbench/data-query",
  component: lazyRouteComponent(
    () => import("./pages/workbench/data-query"),
    "WorkbenchDataQueryPage",
  ),
});

const workbenchOrderRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/workbench/orders/$businessKey",
  component: lazyRouteComponent(
    () => import("./pages/workbench/orders/$businessKey"),
    "WorkbenchOrderDetailPlaceholderPage",
  ),
});

export const routeTree = rootRoute.addChildren([
  homeRoute,
  tablesRoute,
  adminDictsRoute,
  adminDispatchersRoute,
  modelingRoute,
  modelingTypeRoute,
  formsRoute,
  formDesignerRoute,
  formPreviewRoute,
  flowFormsRoute,
  flowFormWorkbenchRoute,
  workbenchLaunchRoute,
  workbenchLaunchFormRoute,
  workbenchDataQueryRoute,
  workbenchOrderRoute,
]);
