import {
  createRootRoute,
  createRoute,
  lazyRouteComponent,
  Outlet,
  redirect,
  useNavigate,
  useParams,
} from "@tanstack/react-router";
import { lazy, Suspense, type ComponentType } from "react";
import * as stylex from "@stylexjs/stylex";
import { Button, Empty } from "@kortex/ui";
import { AppShell } from "./components/app-shell";
import { ZoneLayout, type ZoneMeta } from "./components/zone-layout";

// 路由代码式集中（单点路由表——架构规则 8）；路由级代码分割经 lazyRouteComponent 动态拉取。
// 文件式路由（Router 插件生成 routeTree）迁移随页面量增长再评估（承原仓立场）。
//
// 路由结构 = 分区布局路由 + 资源嵌套（路由布局方案 §3.1/§3.2，2026-11-24）：
//   /{分区}/{模块}/{资源}[/{资源键}][/{子资源或页签}]
// 分区（workbench/design/admin）挂 ZoneLayout——面包屑/导航高亮/文档标题唯一数据源 = staticData；
// 页面内禁止手写 crumb/crumbCurrent（§7.2 禁则）。页签 = 子路由（plain 路由 = 概览页签）。
// 新建固定 new；动作不进 URL（发布/启停等 = 按钮 + 请求）；旧路径重定向保留一个版本周期（§4.4）。
// 列表页筛选/分页状态进 URL（§3.4）：集合路由统一 validateSearch——页面经 useSearch({from}) 读、
// navigate({search}) 写；validateSearch 之外的键随导航丢弃（可刷新/可分享纪律的类型源在本表）。

declare module "@tanstack/react-router" {
  interface StaticDataRouteOption extends ZoneMeta {}
}

/** validateSearch 帮手：字符串/数字可选位（URL 状态纪律 §3.4） */
function optStr(value: unknown): string | undefined {
  return typeof value === "string" && value !== "" ? value : undefined;
}
function optNum(value: unknown): number | undefined {
  if (typeof value === "number" && Number.isFinite(value)) return value;
  // 硬加载 URL 的 search 值恒为字符串（?page=2 → "2"）——SPA 内导航才是 number，双形态都收
  if (typeof value === "string" && value !== "") {
    const n = Number(value);
    if (Number.isFinite(n)) return n;
  }
  return undefined;
}
/** 集合页通用筛选位（关键词/状态/页码/页大小——各页按需取子集；可选属性须显式声明，
 * 否则 TanStack 将其推为 navigate 必填 search） */
interface ListSearch {
  keyword?: string;
  status?: string;
  tab?: string;
  predicate?: string;
  page?: number;
  size?: number;
}
function listSearch(search: Record<string, unknown>): ListSearch {
  return {
    keyword: optStr(search.keyword),
    status: optStr(search.status),
    tab: optStr(search.tab),
    predicate: optStr(search.predicate),
    page: optNum(search.page),
    size: optNum(search.size),
  };
}

const rootRoute = createRootRoute({
  component: () => (
    <AppShell>
      <Outlet />
    </AppShell>
  ),
  notFoundComponent: NotFoundView,
});

// ---- 分区布局路由（ZoneLayout = 左栏二级导航 + 面包屑 + 内容容器） ----

const zoneOutlet = () => (
  <ZoneLayout>
    <Outlet />
  </ZoneLayout>
);

const execZoneRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "workbench",
  component: zoneOutlet,
});

const designZoneRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "design",
  component: zoneOutlet,
});

const adminZoneRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "admin",
  component: zoneOutlet,
});

// ---- 旧路径重定向（§4.4——保留一个版本周期后删除；E2E/smoke 各留一条覆盖） ----

/** 旧 → 新重定向对账表（路由清单测试 + smoke 断言共用） */
export const LEGACY_REDIRECTS: readonly { from: string; to: string }[] = [
  { from: "/", to: "/workbench/orders" },
  { from: "/workbench/launch", to: "/workbench/orders/new" },
  { from: "/workbench/launch/$formKey", to: "/workbench/orders/new/$formKey" },
  { from: "/admin/form-widgets", to: "/admin/widgets" },
  { from: "/admin/org", to: "/admin/org/units" },
  { from: "/admin/sla", to: "/admin/sla/policies" },
  { from: "/messages/rules", to: "/admin/messages/rules" },
  { from: "/messages/rules/$ruleKey", to: "/admin/messages/rules/$ruleKey" },
  { from: "/messages/templates", to: "/admin/messages/templates" },
  { from: "/messages/templates/$templateKey", to: "/admin/messages/templates/$templateKey" },
  { from: "/messages/channels", to: "/admin/messages/channels" },
  { from: "/messages/channels/$channelKey", to: "/admin/messages/channels/$channelKey" },
  { from: "/messages/audit", to: "/admin/messages/audit" },
  { from: "/messages/audit/$id", to: "/admin/messages/audit/$id" },
  { from: "/messages/stats", to: "/admin/messages/stats" },
  { from: "/messages/outbox", to: "/admin/messages/dead-letters" },
];

const rootRedirectRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/",
  beforeLoad: () => {
    throw redirect({ to: "/workbench/orders" });
  },
});

const legacyLaunchRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/workbench/launch",
  beforeLoad: () => {
    throw redirect({ to: "/workbench/orders/new" });
  },
});

const legacyLaunchFormRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/workbench/launch/$formKey",
  beforeLoad: ({ params }) => {
    throw redirect({ to: "/workbench/orders/new/$formKey", params: { formKey: params.formKey } });
  },
});

const legacyFormWidgetsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/form-widgets",
  beforeLoad: () => {
    throw redirect({ to: "/admin/widgets" });
  },
});

const legacyOrgRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org",
  beforeLoad: () => {
    throw redirect({ to: "/admin/org/units" });
  },
});

const legacySlaRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/sla",
  beforeLoad: () => {
    throw redirect({ to: "/admin/sla/policies" });
  },
});

const legacyMessagesRulesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/rules",
  beforeLoad: () => {
    throw redirect({ to: "/admin/messages/rules" });
  },
});

const legacyMessagesRuleRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/rules/$ruleKey",
  beforeLoad: ({ params }) => {
    throw redirect({ to: "/admin/messages/rules/$ruleKey", params: { ruleKey: params.ruleKey } });
  },
});

const legacyMessagesTemplatesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/templates",
  beforeLoad: () => {
    throw redirect({ to: "/admin/messages/templates" });
  },
});

const legacyMessagesTemplateRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/templates/$templateKey",
  beforeLoad: ({ params }) => {
    throw redirect({
      to: "/admin/messages/templates/$templateKey",
      params: { templateKey: params.templateKey },
    });
  },
});

const legacyMessagesChannelsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/channels",
  beforeLoad: () => {
    throw redirect({ to: "/admin/messages/channels" });
  },
});

const legacyMessagesChannelRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/channels/$channelKey",
  beforeLoad: ({ params }) => {
    throw redirect({
      to: "/admin/messages/channels/$channelKey",
      params: { channelKey: params.channelKey },
    });
  },
});

const legacyMessagesAuditRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/audit",
  beforeLoad: () => {
    throw redirect({ to: "/admin/messages/audit" });
  },
});

const legacyMessagesAuditDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/audit/$id",
  beforeLoad: ({ params }) => {
    throw redirect({ to: "/admin/messages/audit/$id", params: { id: params.id } });
  },
});

const legacyMessagesStatsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/stats",
  beforeLoad: () => {
    throw redirect({ to: "/admin/messages/stats" });
  },
});

const legacyMessagesOutboxRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/outbox",
  beforeLoad: () => {
    throw redirect({ to: "/admin/messages/dead-letters" });
  },
});

// ---- 404（rootRoute notFoundComponent——路由布局方案 §8 M1 交付物） ----

const notFoundStyles = stylex.create({
  wrap: {
    alignItems: "center",
    display: "flex",
    flex: 1,
    flexDirection: "column",
    gap: 12,
    justifyContent: "center",
    padding: 48,
  },
});

export function NotFoundView() {
  const navigate = useNavigate();
  return (
    <div {...stylex.props(notFoundStyles.wrap)}>
      <Empty
        text="页面不存在或已被移动。旧路径重定向保留一个版本周期，之后请更新书签。"
        action={
          <Button variant="primary" onClick={() => void navigate({ to: "/workbench/orders" })}>
            返回工单列表
          </Button>
        }
      />
    </div>
  );
}

// ---- 工作台分区（exec） ----

const workbenchOrdersRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders",
  validateSearch: listSearch,
  staticData: {
    nav: "workbench.orders",
    breadcrumb: ["workbench", "workbench.wo"],
    titleKey: "nav.item.workbench.orders",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/workbench/orders"),
    "WorkbenchOrdersListPage",
  ),
});

const workbenchOrdersNewRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/new",
  staticData: {
    nav: "workbench.ordersNew",
    breadcrumb: ["workbench", "workbench.wo"],
    titleKey: "nav.item.workbench.ordersNew",
    layout: "wizard",
  },
  component: lazyRouteComponent(
    () => import("./pages/workbench/orders/new"),
    "WorkbenchOrderNewPage",
  ),
});

const workbenchOrdersNewFormRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/new/$formKey",
  validateSearch: (
    search: Record<string, unknown>,
  ): { typeCode?: string; typeName?: string; draftId?: string } => ({
    typeCode: typeof search.typeCode === "string" ? search.typeCode : undefined,
    typeName: typeof search.typeName === "string" ? search.typeName : undefined,
    draftId: typeof search.draftId === "string" ? search.draftId : undefined,
  }),
  staticData: {
    nav: "workbench.ordersNew",
    breadcrumb: ["workbench", "workbench.wo", "workbench.ordersNew"],
    titleKey: "page.workbench.orderNewFill",
    layout: "form",
  },
  component: lazyRouteComponent(
    () => import("./pages/workbench/orders/new/$formKey"),
    "WorkbenchOrderNewFillPage",
  ),
});

const workbenchTodosRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "todos",
  validateSearch: listSearch,
  staticData: {
    nav: "workbench.todos",
    breadcrumb: ["workbench", "workbench.wo"],
    titleKey: "nav.item.workbench.todos",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/workbench/todos"), "WorkbenchTodosPage"),
});

const workbenchTodoDetailRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "todos/$taskId",
  staticData: {
    nav: "workbench.todos",
    breadcrumb: ["workbench", "workbench.wo", "workbench.todos"],
    titleKey: "page.workbench.todoDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/workbench/todos/$taskId"),
    "WorkbenchTodoDetailPage",
  ),
});

const workbenchDraftsRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "drafts",
  validateSearch: listSearch,
  staticData: {
    nav: "workbench.drafts",
    breadcrumb: ["workbench", "workbench.wo"],
    titleKey: "nav.item.workbench.drafts",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/workbench/drafts"), "WorkbenchDraftsPage"),
});

const workbenchOrderDetailRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/$businessKey",
  staticData: {
    nav: "workbench.orders",
    breadcrumb: ["workbench", "workbench.wo", "workbench.orders"],
    titleKey: "page.workbench.orderDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/workbench/orders/$businessKey"),
    "WorkbenchOrderDetailPage",
  ),
});

// ---- 工单详情页签（W2 批——页签 = 子路由；页签组件为 businessKey 形参形态，
// lazy chunk + params 转发薄壳（formDesignerRoute 的 *Route 包装先例） ----

const orderTabLazy = (
  loader: () => Promise<Record<string, unknown>>,
  pick: (m: Record<string, unknown>) => ComponentType<{ businessKey: string }>,
) =>
  lazy(async () => {
    const m = await loader();
    return { default: pick(m) };
  });

const orderFormTabLazy = orderTabLazy(
  () => import("./pages/workbench/orders/$businessKey/form-tab"),
  (m) => m.OrderFormTab as ComponentType<{ businessKey: string }>,
);
const orderFlowTabLazy = orderTabLazy(
  () => import("./pages/workbench/orders/$businessKey/flow-tab"),
  (m) => m.OrderFlowTab as ComponentType<{ businessKey: string }>,
);
const orderApprovalsTabLazy = orderTabLazy(
  () => import("./pages/workbench/orders/$businessKey/approvals-tab"),
  (m) => m.OrderApprovalsTab as ComponentType<{ businessKey: string }>,
);
const orderVersionsTabLazy = orderTabLazy(
  () => import("./pages/workbench/orders/$businessKey/versions-tab"),
  (m) => m.OrderVersionsTab as ComponentType<{ businessKey: string }>,
);

function orderTabComponent(Lazy: ComponentType<{ businessKey: string }>) {
  return function OrderTabRoute() {
    const { businessKey } = useParams({ strict: false }) as { businessKey: string };
    return (
      <Suspense fallback={null}>
        <Lazy businessKey={businessKey} />
      </Suspense>
    );
  };
}

const workbenchOrderFormTabRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/$businessKey/form",
  staticData: {
    nav: "workbench.orders",
    breadcrumb: ["workbench", "workbench.wo", "workbench.orders"],
    titleKey: "page.workbench.orderFormTab",
    layout: "detail",
  },
  component: orderTabComponent(orderFormTabLazy),
});

const workbenchOrderFlowTabRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/$businessKey/flow",
  staticData: {
    nav: "workbench.orders",
    breadcrumb: ["workbench", "workbench.wo", "workbench.orders"],
    titleKey: "page.workbench.orderFlowTab",
    layout: "detail",
  },
  component: orderTabComponent(orderFlowTabLazy),
});

const workbenchOrderApprovalsTabRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/$businessKey/approvals",
  staticData: {
    nav: "workbench.orders",
    breadcrumb: ["workbench", "workbench.wo", "workbench.orders"],
    titleKey: "page.workbench.orderApprovalsTab",
    layout: "detail",
  },
  component: orderTabComponent(orderApprovalsTabLazy),
});

const workbenchOrderVersionsTabRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "orders/$businessKey/versions",
  staticData: {
    nav: "workbench.orders",
    breadcrumb: ["workbench", "workbench.wo", "workbench.orders"],
    titleKey: "page.workbench.orderVersionsTab",
    layout: "detail",
  },
  component: orderTabComponent(orderVersionsTabLazy),
});

const workbenchDataQueryRoute = createRoute({
  getParentRoute: () => execZoneRoute,
  path: "data-query",
  validateSearch: listSearch,
  staticData: {
    nav: "workbench.dataQuery",
    breadcrumb: ["workbench", "workbench.data"],
    titleKey: "nav.item.workbench.dataQuery",
    layout: "list",
    width: 1720,
  },
  component: lazyRouteComponent(
    () => import("./pages/workbench/data-query"),
    "WorkbenchDataQueryPage",
  ),
});

// ---- 设计中心分区（design） ----

const modelingRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "modeling",
  staticData: {
    nav: "design.modeling",
    breadcrumb: ["design"],
    titleKey: "nav.item.design.modeling",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/design/modeling"), "ModelingWorkbenchPage"),
});

const modelingTypeRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "modeling/$typeCode",
  staticData: {
    nav: "design.modeling",
    breadcrumb: ["design", "design.modeling"],
    titleKey: "page.design.modelingSession",
    layout: "designer",
  },
  // 会话壳（概览 = plain 精确匹配，页签子路由经 <Outlet/>——W3 批 R14 会话页签路由化）
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/type-session"),
    "ModelingTypeSessionPage",
  ),
});

// 建模会话页签（W3 批——组件经 session-context 消费会话，零形参；titleKey = 页签文案，
// 末级 crumb 随 titleKey，数组只放中间层前缀键）
const modelingTabStatic = {
  nav: "design.modeling",
  breadcrumb: ["design", "design.modeling"],
  layout: "designer",
} as const;

const modelingTypeFormRoute = createRoute({
  getParentRoute: () => modelingTypeRoute,
  path: "form",
  staticData: { ...modelingTabStatic, titleKey: "modeling.tabCanvas" },
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/session-parts/canvas"),
    "ModelingSessionFormCanvas",
  ),
});

const modelingTypeFlowRoute = createRoute({
  getParentRoute: () => modelingTypeRoute,
  path: "flow",
  staticData: { ...modelingTabStatic, titleKey: "modeling.tabFlowCanvas" },
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/session-parts/flow"),
    "ModelingSessionFlowCanvas",
  ),
});

const modelingTypeBindingsRoute = createRoute({
  getParentRoute: () => modelingTypeRoute,
  path: "bindings",
  staticData: { ...modelingTabStatic, titleKey: "modeling.tabBinding" },
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/session-parts/bindings"),
    "ModelingSessionBindings",
  ),
});

const modelingTypeReleaseRoute = createRoute({
  getParentRoute: () => modelingTypeRoute,
  path: "release",
  staticData: { ...modelingTabStatic, titleKey: "modeling.tabRelease" },
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/session-parts/release"),
    "ModelingSessionRelease",
  ),
});

const modelingTypeWizardRoute = createRoute({
  getParentRoute: () => modelingTypeRoute,
  path: "wizard",
  staticData: { ...modelingTabStatic, titleKey: "modeling.tabWizard" },
  component: lazyRouteComponent(
    () => import("./pages/design/modeling/session-parts/wizard"),
    "ModelingSessionWizard",
  ),
});

const formsRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "forms",
  validateSearch: listSearch,
  staticData: {
    nav: "design.forms",
    breadcrumb: ["design", "design.form"],
    titleKey: "nav.item.design.forms",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/design/forms"), "FormsListPage"),
});

const formDesignerRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "forms/$formKey",
  staticData: {
    nav: "design.forms",
    breadcrumb: ["design", "design.form", "design.forms"],
    titleKey: "page.design.formDesigner",
    layout: "designer",
  },
  // 满高包装（§2-10：calc(100vh-48px) 顶栏让位 + 页面 overflow hidden——页面级不出滚动条）
  component: lazyRouteComponent(() => import("./pages/design/forms/$formKey"), "FormDesignerRoute"),
});

const formsNewRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "forms/new",
  staticData: {
    nav: "design.forms",
    breadcrumb: ["design", "design.form", "design.forms"],
    titleKey: "page.design.formCreate",
    layout: "form",
  },
  component: lazyRouteComponent(() => import("./pages/design/forms/new"), "FormsCreatePage"),
});

const formVersionsRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "forms/$formKey/versions",
  staticData: {
    nav: "design.forms",
    breadcrumb: ["design", "design.form", "design.forms"],
    titleKey: "page.design.formVersions",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/forms/$formKey/versions"),
    "FormVersionsPage",
  ),
});

// ---- 流程定义（W3 批——只读清单 + 画布详情；契约无创建/导入端点，列表页禁用占位） ----

const processesRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "processes",
  validateSearch: listSearch,
  staticData: {
    nav: "design.processes",
    breadcrumb: ["design", "design.flow"],
    titleKey: "nav.item.design.processes",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/processes"),
    "ProcessDefinitionsListPage",
  ),
});

const processDetailRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "processes/$defKey",
  staticData: {
    nav: "design.processes",
    breadcrumb: ["design", "design.flow", "design.processes"],
    titleKey: "page.design.processDesigner",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/processes/$defKey"),
    "ProcessDesignerPage",
  ),
});

const formPreviewRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "forms/$formKey/preview",
  staticData: {
    nav: "design.forms",
    breadcrumb: ["design", "design.form", "design.forms"],
    titleKey: "page.design.formPreview",
    layout: "form",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/forms/$formKey/preview"),
    "FormPreviewFillPage",
  ),
});

const flowFormsRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "flow-forms",
  validateSearch: listSearch,
  staticData: {
    nav: "design.flowForms",
    breadcrumb: ["design", "design.form"],
    titleKey: "nav.item.design.flowForms",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/design/flow-forms"), "FlowFormsListPage"),
});

const flowFormWorkbenchRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "flow-forms/$formKey",
  // ?step=N 七步工作台步骤位（W3 批——落解锁域内才采纳，硬锁不破）
  validateSearch: (search: Record<string, unknown>): { step?: number } => ({
    step: optNum(search.step),
  }),
  staticData: {
    nav: "design.flowForms",
    breadcrumb: ["design", "design.form", "design.flowForms"],
    titleKey: "page.design.flowWorkbench",
    layout: "designer",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/flow-forms/$formKey"),
    "FlowFormWorkbenchPage",
  ),
});

const flowFormPreviewRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "flow-forms/$formKey/preview",
  staticData: {
    nav: "design.flowForms",
    breadcrumb: ["design", "design.form", "design.flowForms"],
    titleKey: "page.design.flowPreview",
    layout: "form",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/flow-forms/$formKey/preview-page"),
    "FlowFormNodePreviewPage",
  ),
});

const tablesRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "tables",
  validateSearch: listSearch,
  staticData: {
    nav: "design.tables",
    breadcrumb: ["design", "design.data"],
    titleKey: "nav.item.design.tables",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/design/tables"), "TablesListPage"),
});

const tablesNewRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "tables/new",
  staticData: {
    nav: "design.tables",
    breadcrumb: ["design", "design.data", "design.tables"],
    titleKey: "page.design.tableNew",
    layout: "form",
    width: 960,
  },
  component: lazyRouteComponent(
    () => import("./pages/design/tables/create-page"),
    "TableCreatePage",
  ),
});

const tableModelingRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "tables/$tableKey",
  staticData: {
    nav: "design.tables",
    breadcrumb: ["design", "design.data", "design.tables"],
    titleKey: "page.design.tableStructure",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/tables/modeling-page"),
    "TableModelingPage",
  ),
});

const tablePlansRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "tables/$tableKey/plans",
  staticData: {
    nav: "design.tables",
    breadcrumb: ["design", "design.data", "design.tables"],
    titleKey: "page.design.tablePlans",
    layout: "detail",
  },
  component: lazyRouteComponent(() => import("./pages/design/tables/plans-page"), "TablePlansPage"),
});

const tableLogsRoute = createRoute({
  getParentRoute: () => designZoneRoute,
  path: "tables/$tableKey/ddl-logs",
  staticData: {
    nav: "design.tables",
    breadcrumb: ["design", "design.data", "design.tables"],
    titleKey: "page.design.tableDdlLogs",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/design/tables/logs-page"),
    "TableDdlLogsPage",
  ),
});

// ---- 系统管理分区（admin） ----

const adminDictsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dicts",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.dicts",
    breadcrumb: ["admin", "admin.master"],
    titleKey: "nav.item.admin.dicts",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/meta"), "AdminDictsListPage"),
});

const adminDictDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dicts/$dictKey",
  staticData: {
    nav: "admin.dicts",
    breadcrumb: ["admin", "admin.master", "admin.dicts"],
    titleKey: "page.admin.dictDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/meta/dict-detail"),
    "DictTypeDetailPage",
  ),
});

const adminWoTypesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "wo-types",
  staticData: {
    nav: "admin.woTypes",
    breadcrumb: ["admin", "admin.master"],
    titleKey: "nav.item.admin.woTypes",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/meta/wotypes-page"), "WoTypesTreePage"),
});

const adminWoTypeDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "wo-types/$typeCode",
  staticData: {
    nav: "admin.woTypes",
    breadcrumb: ["admin", "admin.master", "admin.woTypes"],
    titleKey: "page.admin.woTypeDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/meta/wotype-detail"),
    "WoTypeDetailPage",
  ),
});

// 组件注册表管理页（todo-list 任务 3 前端半批——消费 D20 注册表契约 /form-widgets 族；
// 旧路径 /admin/form-widgets 重定向——§4.4）
const adminWidgetsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "widgets",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.widgets",
    breadcrumb: ["admin", "admin.master"],
    titleKey: "nav.item.admin.widgets",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/widgets"), "FormWidgetsAdminPage"),
});

// 分派器目录（2026-11-15 自「分派器与网格资产」拆出独立页——清单只读 + 启停；
// L2a 主从联动为 UI 规范 sanctioned 形态，详情路由随下批评估）
const adminDispatchersRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dispatch/dispatchers",
  // ?type= 深链预选分派器类别（W5 补缺批——清单页读取后滚到对应类别卡）
  validateSearch: (search: Record<string, unknown>): { type?: string } => ({
    type: optStr(search.type),
  }),
  staticData: {
    nav: "admin.dispatch.dispatchers",
    breadcrumb: ["admin", "admin.dispatch"],
    titleKey: "nav.item.admin.dispatch.dispatchers",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/dispatch/dispatchers"),
    "DispatcherCatalogPage",
  ),
});

// ---- 分派规则（W5 补缺批——dispatch 22 path 契约首次管理页消费） ----

const adminDispatchRulesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dispatch/rules",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.dispatch.rules",
    breadcrumb: ["admin", "admin.dispatch"],
    titleKey: "nav.item.admin.dispatch.rules",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/dispatch/rules"),
    "DispatchRulesListPage",
  ),
});

const adminDispatchRuleRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dispatch/rules/$id",
  staticData: {
    nav: "admin.dispatch.rules",
    breadcrumb: ["admin", "admin.dispatch", "admin.dispatch.rules"],
    titleKey: "page.admin.dispatchRuleDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/dispatch/rules/detail"),
    "DispatchRuleDetailPage",
  ),
});

const adminDispatchRuleVersionsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dispatch/rules/$id/versions",
  staticData: {
    nav: "admin.dispatch.rules",
    breadcrumb: ["admin", "admin.dispatch", "admin.dispatch.rules"],
    titleKey: "page.admin.dispatchRuleVersions",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/dispatch/rules/versions"),
    "DispatchRuleVersionsPage",
  ),
});

// ---- 操作日志/轨迹（W5 补缺批——audit 域三读契约首次前端消费；导航挂「接入与审计」组） ----

const adminAuditOpLogsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "audit/op-logs",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.audit.opLogs",
    breadcrumb: ["admin", "admin.access"],
    titleKey: "nav.item.admin.audit.opLogs",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/audit"), "AuditOpLogsListPage"),
});

const adminAuditOpLogRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "audit/op-logs/$id",
  staticData: {
    nav: "admin.audit.opLogs",
    breadcrumb: ["admin", "admin.access", "admin.audit.opLogs"],
    titleKey: "page.admin.auditLogDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/audit/op-log-detail"),
    "OpLogDetailPage",
  ),
});

const adminAuditTraceRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "audit/traces/$traceId",
  staticData: {
    nav: "admin.audit.opLogs",
    breadcrumb: ["admin", "admin.access", "admin.audit.opLogs"],
    titleKey: "page.admin.auditTrace",
    layout: "detail",
  },
  component: lazyRouteComponent(() => import("./pages/admin/audit/trace"), "AuditTracePage"),
});

// ---- 人员组织域管理面（todo-list 任务 7——后端 W0–W3 已就绪，纯前端消费） ----

const adminOrgUnitsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/units",
  staticData: {
    nav: "admin.org.units",
    breadcrumb: ["admin", "admin.org"],
    titleKey: "nav.item.admin.org.units",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org"), "OrgAdminPage"),
});

const adminOrgCrewsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/crews",
  staticData: {
    nav: "admin.org.crews",
    breadcrumb: ["admin", "admin.org"],
    titleKey: "nav.item.admin.org.crews",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/crews-page"), "CrewTreesPage"),
});

const adminOrgPeopleRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people",
  validateSearch: (search: Record<string, unknown>): ListSearch & { orgId?: string } => ({
    ...listSearch(search),
    orgId: optStr(search.orgId),
  }),
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org"],
    titleKey: "nav.item.admin.org.people",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/people-page"), "PeopleListPage"),
});

const adminOrgPersonRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people/$personId",
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org", "admin.org.people"],
    titleKey: "page.admin.personDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/org/person-detail-page"),
    "PersonDetailPage",
  ),
});

const adminOrgRolesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/roles",
  staticData: {
    nav: "admin.org.roles",
    breadcrumb: ["admin", "admin.org"],
    titleKey: "nav.item.admin.org.roles",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/roles-page"), "RolesPage"),
});

const adminOrgProxiesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/proxies",
  staticData: {
    nav: "admin.org.proxies",
    breadcrumb: ["admin", "admin.org"],
    titleKey: "nav.item.admin.org.proxies",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/proxies-page"), "ProxiesPage"),
});

const adminOrgWorkloadRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/workload",
  staticData: {
    nav: "admin.org.workload",
    breadcrumb: ["admin", "admin.org"],
    titleKey: "nav.item.admin.org.workload",
    layout: "dashboard",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/workload-page"), "WorkloadPage"),
});

// ---- SLA 域管理面（todo-list 任务 8a——后端 S0–S2 + 8b S3/S4/S6 已就绪；
// 旧路径 /admin/sla 重定向——§4.4） ----

const adminSlaPoliciesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/policies",
  staticData: {
    nav: "admin.sla.policies",
    breadcrumb: ["admin", "admin.sla"],
    titleKey: "nav.item.admin.sla.policies",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/admin/sla/sla-page"), "SlaPoliciesListPage"),
});

const adminSlaEscalationsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/escalations",
  staticData: {
    nav: "admin.sla.escalations",
    breadcrumb: ["admin", "admin.sla"],
    titleKey: "nav.item.admin.sla.escalations",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/escalations-page"),
    "EscalationsListPage",
  ),
});

const adminSlaEscalationEditorRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/escalations/$escalationKey",
  staticData: {
    nav: "admin.sla.escalations",
    breadcrumb: ["admin", "admin.sla", "admin.sla.escalations"],
    titleKey: "page.admin.slaEscalationEditor",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/escalation-editor-page"),
    "EscalationEditorPage",
  ),
});

const adminSlaExecutionsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/executions",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.sla.executions",
    breadcrumb: ["admin", "admin.sla"],
    titleKey: "nav.item.admin.sla.executions",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/executions-page"),
    "EscalationExecutionsPage",
  ),
});

const adminSlaDeadlinesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/deadlines",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.sla.deadlines",
    breadcrumb: ["admin", "admin.sla"],
    titleKey: "nav.item.admin.sla.deadlines",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/deadlines-page"),
    "SlaDeadlinesPage",
  ),
});

// ---- 详情/页签族（W4 批——页签 = 兄弟叶子路由：每页签自带完整 scaffold
// 〔PageHeader + RouteTabs + 内容〕，RouteTabs onNavigate 改 URL，无壳/Outlet；
// 参数读取统一 useParams({ strict: false })——兄弟叶子 from 受限读取会抛 active match）----

const adminDictItemsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "dicts/$dictKey/items",
  staticData: {
    nav: "admin.dicts",
    breadcrumb: ["admin", "admin.master", "admin.dicts"],
    titleKey: "page.admin.dictItems",
    layout: "detail",
  },
  component: lazyRouteComponent(() => import("./pages/admin/meta/dict-items"), "DictItemsTab"),
});

const adminWoTypeNewRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "wo-types/new",
  staticData: {
    nav: "admin.woTypes",
    breadcrumb: ["admin", "admin.master", "admin.woTypes"],
    titleKey: "page.admin.woTypeNew",
    layout: "form",
  },
  component: lazyRouteComponent(() => import("./pages/admin/meta/wotype-new"), "WoTypeCreatePage"),
});

const adminWoTypeFormRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "wo-types/$typeCode/form",
  staticData: {
    nav: "admin.woTypes",
    breadcrumb: ["admin", "admin.master", "admin.woTypes"],
    titleKey: "page.admin.woTypeForm",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/meta/wotype-form-tab"),
    "WoTypeFormTab",
  ),
});

const adminWidgetDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "widgets/$widgetKey",
  staticData: {
    nav: "admin.widgets",
    breadcrumb: ["admin", "admin.master", "admin.widgets"],
    titleKey: "page.admin.widgetDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/widgets/widget-detail"),
    "WidgetDetailPage",
  ),
});

const adminOrgUnitDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/units/$orgId",
  staticData: {
    nav: "admin.org.units",
    breadcrumb: ["admin", "admin.org", "admin.org.units"],
    titleKey: "page.admin.orgUnitDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/unit-detail"), "OrgUnitDetailPage"),
});

const adminOrgCrewDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/crews/$treeKey",
  staticData: {
    nav: "admin.org.crews",
    breadcrumb: ["admin", "admin.org", "admin.org.crews"],
    titleKey: "page.admin.crewDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/crew-detail"), "CrewDetailPage"),
});

const adminOrgPersonNewRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people/new",
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org", "admin.org.people"],
    titleKey: "page.admin.peopleNew",
    layout: "form",
    width: 960,
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/org/person-create"),
    "PersonCreatePage",
  ),
});

// 人员详情四页签（plain=概览已注册；页签兄弟叶子，titleKey 复用 personDetail——末级一致）

const adminOrgPersonOrgsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people/$personId/orgs",
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org", "admin.org.people"],
    titleKey: "page.admin.personDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(() => import("./pages/admin/org/person-orgs-tab"), "PersonOrgsTab"),
});

const adminOrgPersonRolesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people/$personId/roles",
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org", "admin.org.people"],
    titleKey: "page.admin.personDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/org/person-roles-tab"),
    "PersonRolesTab",
  ),
});

const adminOrgPersonSkillsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people/$personId/skills",
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org", "admin.org.people"],
    titleKey: "page.admin.personDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/org/person-skills-tab"),
    "PersonSkillsTab",
  ),
});

const adminOrgPersonWorkloadRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "org/people/$personId/workload",
  staticData: {
    nav: "admin.org.people",
    breadcrumb: ["admin", "admin.org", "admin.org.people"],
    titleKey: "page.admin.personDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/org/person-workload-tab"),
    "PersonWorkloadTab",
  ),
});

// SLA 策略详情三页签（概览/ttr/escalation——兄弟叶子）

const adminSlaPolicyDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/policies/$slaKey",
  staticData: {
    nav: "admin.sla.policies",
    breadcrumb: ["admin", "admin.sla", "admin.sla.policies"],
    titleKey: "page.admin.slaPolicyDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/policy-detail"),
    "SlaPolicyDetailPage",
  ),
});

const adminSlaPolicyTtrRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/policies/$slaKey/ttr",
  staticData: {
    nav: "admin.sla.policies",
    breadcrumb: ["admin", "admin.sla", "admin.sla.policies"],
    titleKey: "page.admin.slaPolicyTtr",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/policy-ttr-tab"),
    "SlaPolicyTtrTab",
  ),
});

const adminSlaPolicyEscalationRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "sla/policies/$slaKey/escalation",
  staticData: {
    nav: "admin.sla.policies",
    breadcrumb: ["admin", "admin.sla", "admin.sla.policies"],
    titleKey: "page.admin.slaPolicyEscalation",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/policy-escalation-tab"),
    "SlaPolicyEscalationTab",
  ),
});

// ---- 消息通知域（todo-list 任务 9b——六管理页族迁 /admin/messages/*（§10-5）；
// 通知中心 /messages 保留个人语义（plain 布局，不进左栏导航——§2.2））----

const messagesCenterRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages",
  staticData: {
    nav: "workbench.messages",
    breadcrumb: ["workbench"],
    titleKey: "page.messages.center",
    layout: "plain",
  },
  component: lazyRouteComponent(() => import("./pages/messages"), "NotificationCenterPage"),
});

const adminMessagesRulesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/rules",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.messages.rules",
    breadcrumb: ["admin", "admin.message"],
    titleKey: "nav.item.admin.messages.rules",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/messages/rules-page"), "RulesListPage"),
});

const adminMessagesRuleRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/rules/$ruleKey",
  staticData: {
    nav: "admin.messages.rules",
    breadcrumb: ["admin", "admin.message", "admin.messages.rules"],
    titleKey: "page.messages.ruleEditor",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/messages/rule-editor-page"),
    "RuleEditorPage",
  ),
});

const adminMessagesTemplatesRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/templates",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.messages.templates",
    breadcrumb: ["admin", "admin.message"],
    titleKey: "nav.item.admin.messages.templates",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/messages/templates-page"),
    "TemplatesListPage",
  ),
});

const adminMessagesTemplateRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/templates/$templateKey",
  staticData: {
    nav: "admin.messages.templates",
    breadcrumb: ["admin", "admin.message", "admin.messages.templates"],
    titleKey: "page.messages.templateEditor",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/messages/template-editor-page"),
    "TemplateEditorPage",
  ),
});

const adminMessagesChannelsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/channels",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.messages.channels",
    breadcrumb: ["admin", "admin.message"],
    titleKey: "nav.item.admin.messages.channels",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/messages/channels-page"), "ChannelsListPage"),
});

const adminMessagesChannelRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/channels/$channelKey",
  staticData: {
    nav: "admin.messages.channels",
    breadcrumb: ["admin", "admin.message", "admin.messages.channels"],
    titleKey: "page.messages.channelDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/messages/channel-detail-page"),
    "ChannelDetailPage",
  ),
});

const adminMessagesAuditRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/audit",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.messages.audit",
    breadcrumb: ["admin", "admin.message"],
    titleKey: "nav.item.admin.messages.audit",
    layout: "list",
  },
  component: lazyRouteComponent(() => import("./pages/messages/audit-page"), "AuditListPage"),
});

const adminMessagesAuditDetailRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/audit/$id",
  staticData: {
    nav: "admin.messages.audit",
    breadcrumb: ["admin", "admin.message", "admin.messages.audit"],
    titleKey: "page.messages.auditDetail",
    layout: "detail",
  },
  component: lazyRouteComponent(
    () => import("./pages/messages/audit-detail-page"),
    "AuditDetailPage",
  ),
});

const adminMessagesStatsRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/stats",
  staticData: {
    nav: "admin.messages.stats",
    breadcrumb: ["admin", "admin.message"],
    titleKey: "nav.item.admin.messages.stats",
    layout: "dashboard",
  },
  component: lazyRouteComponent(() => import("./pages/messages/stats-page"), "MessageStatsPage"),
});

const adminMessagesDeadLettersRoute = createRoute({
  getParentRoute: () => adminZoneRoute,
  path: "messages/dead-letters",
  validateSearch: listSearch,
  staticData: {
    nav: "admin.messages.deadLetters",
    breadcrumb: ["admin", "admin.message"],
    titleKey: "nav.item.admin.messages.deadLetters",
    layout: "list",
  },
  component: lazyRouteComponent(
    () => import("./pages/messages/dead-letters-page"),
    "DeadLettersPage",
  ),
});

export const routeTree = rootRoute.addChildren([
  // 分区布局路由
  execZoneRoute.addChildren([
    workbenchOrdersRoute,
    workbenchOrdersNewRoute,
    workbenchOrdersNewFormRoute,
    workbenchTodosRoute,
    workbenchTodoDetailRoute,
    workbenchDraftsRoute,
    workbenchOrderDetailRoute,
    workbenchOrderFormTabRoute,
    workbenchOrderFlowTabRoute,
    workbenchOrderApprovalsTabRoute,
    workbenchOrderVersionsTabRoute,
    workbenchDataQueryRoute,
  ]),
  designZoneRoute.addChildren([
    modelingRoute,
    modelingTypeRoute.addChildren([
      modelingTypeFormRoute,
      modelingTypeFlowRoute,
      modelingTypeBindingsRoute,
      modelingTypeReleaseRoute,
      modelingTypeWizardRoute,
    ]),
    formsRoute,
    formsNewRoute,
    formDesignerRoute,
    formPreviewRoute,
    formVersionsRoute,
    flowFormsRoute,
    flowFormWorkbenchRoute,
    flowFormPreviewRoute,
    processesRoute,
    processDetailRoute,
    tablesRoute,
    tablesNewRoute,
    tableModelingRoute,
    tablePlansRoute,
    tableLogsRoute,
  ]),
  adminZoneRoute.addChildren([
    adminDictsRoute,
    adminDictDetailRoute,
    adminWoTypesRoute,
    adminWoTypeDetailRoute,
    adminWidgetsRoute,
    adminDispatchersRoute,
    adminDispatchRulesRoute,
    adminDispatchRuleRoute,
    adminDispatchRuleVersionsRoute,
    adminAuditOpLogsRoute,
    adminAuditOpLogRoute,
    adminAuditTraceRoute,
    adminOrgUnitsRoute,
    adminOrgCrewsRoute,
    adminOrgPeopleRoute,
    adminOrgPersonRoute,
    adminOrgRolesRoute,
    adminOrgProxiesRoute,
    adminOrgWorkloadRoute,
    adminSlaPoliciesRoute,
    adminSlaEscalationsRoute,
    adminSlaEscalationEditorRoute,
    adminSlaExecutionsRoute,
    adminSlaDeadlinesRoute,
    adminDictItemsRoute,
    adminWoTypeNewRoute,
    adminWoTypeFormRoute,
    adminWidgetDetailRoute,
    adminOrgUnitDetailRoute,
    adminOrgCrewDetailRoute,
    adminOrgPersonNewRoute,
    adminOrgPersonOrgsRoute,
    adminOrgPersonRolesRoute,
    adminOrgPersonSkillsRoute,
    adminOrgPersonWorkloadRoute,
    adminSlaPolicyDetailRoute,
    adminSlaPolicyTtrRoute,
    adminSlaPolicyEscalationRoute,
    adminMessagesRulesRoute,
    adminMessagesRuleRoute,
    adminMessagesTemplatesRoute,
    adminMessagesTemplateRoute,
    adminMessagesChannelsRoute,
    adminMessagesChannelRoute,
    adminMessagesAuditRoute,
    adminMessagesAuditDetailRoute,
    adminMessagesStatsRoute,
    adminMessagesDeadLettersRoute,
  ]),
  // 个人通知中心（壳级入口，plain 布局）
  messagesCenterRoute,
  // 旧路径重定向（§4.4——保留一个版本周期）
  rootRedirectRoute,
  legacyLaunchRoute,
  legacyLaunchFormRoute,
  legacyFormWidgetsRoute,
  legacyOrgRoute,
  legacySlaRoute,
  legacyMessagesRulesRoute,
  legacyMessagesRuleRoute,
  legacyMessagesTemplatesRoute,
  legacyMessagesTemplateRoute,
  legacyMessagesChannelsRoute,
  legacyMessagesChannelRoute,
  legacyMessagesAuditRoute,
  legacyMessagesAuditDetailRoute,
  legacyMessagesStatsRoute,
  legacyMessagesOutboxRoute,
]);
