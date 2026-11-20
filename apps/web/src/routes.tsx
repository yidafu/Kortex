import { createRootRoute, createRoute, lazyRouteComponent, Outlet } from "@tanstack/react-router";
import { AppShell } from "./components/app-shell";

// 路由代码式集中（单点路由表——架构规则 8）；路由级代码分割经 lazyRouteComponent 动态拉取。
// 文件式路由（Router 插件生成 routeTree）迁移随页面量增长再评估（承原仓立场）。
//
// 页面结构 = 「列表页（入口）+ 详情/编辑/新建页（独立路由）」（todo-list 任务 1，2026-11-16）：
// 每个功能模块先列表后详情；同屏主从（L2a/L3）仅分派器目录保留 sanctioned 形态。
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

// ---- 数据表建模器（R6：清单 → 新建/建模画布/方案与审核/DDL 台账四子页） ----
const tablesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/tables",
  component: lazyRouteComponent(() => import("./pages/design/tables"), "TablesListPage"),
});

const tablesNewRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/tables/new",
  component: lazyRouteComponent(
    () => import("./pages/design/tables/create-page"),
    "TableCreatePage",
  ),
});

const tableModelingRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/tables/$tableKey",
  component: lazyRouteComponent(
    () => import("./pages/design/tables/modeling-page"),
    "TableModelingPage",
  ),
});

const tablePlansRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/tables/$tableKey/plans",
  component: lazyRouteComponent(() => import("./pages/design/tables/plans-page"), "TablePlansPage"),
});

const tableLogsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/tables/$tableKey/ddl-logs",
  component: lazyRouteComponent(
    () => import("./pages/design/tables/logs-page"),
    "TableDdlLogsPage",
  ),
});

// ---- 管理分区（字典类型清单/详情 + 工单类型树/详情——单页双页签已拆） ----
const adminDictsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/dicts",
  component: lazyRouteComponent(() => import("./pages/admin/meta"), "AdminDictsListPage"),
});

const adminDictDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/dicts/$dictKey",
  component: lazyRouteComponent(
    () => import("./pages/admin/meta/dict-detail"),
    "DictTypeDetailPage",
  ),
});

const adminWoTypesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/wo-types",
  component: lazyRouteComponent(() => import("./pages/admin/meta/wotypes-page"), "WoTypesTreePage"),
});

const adminWoTypeDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/wo-types/$typeCode",
  component: lazyRouteComponent(
    () => import("./pages/admin/meta/wotype-detail"),
    "WoTypeDetailPage",
  ),
});

// 组件注册表管理页（todo-list 任务 3 前端半批——消费 D20 注册表契约 /form-widgets 族；
// 写端点后端实现由并行代理在 kortex-design 落码，本页只消费契约）
const adminFormWidgetsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/form-widgets",
  component: lazyRouteComponent(() => import("./pages/admin/widgets"), "FormWidgetsAdminPage"),
});

// 分派器目录（2026-11-15 自「分派器与网格资产」拆出独立页——清单只读 + 启停；
// L3 主从联动为 UI 规范 sanctioned 形态，不再拆详情路由）
const adminDispatchersRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/dispatch/dispatchers",
  component: lazyRouteComponent(
    () => import("./pages/admin/dispatch/dispatchers"),
    "DispatcherCatalogPage",
  ),
});

// ---- 人员组织域管理面（todo-list 任务 7——后端 W0–W3 已就绪，纯前端消费） ----
const adminOrgRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org",
  component: lazyRouteComponent(() => import("./pages/admin/org"), "OrgAdminPage"),
});

const adminOrgCrewsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org/crews",
  component: lazyRouteComponent(() => import("./pages/admin/org/crews-page"), "CrewTreesPage"),
});

const adminOrgPeopleRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org/people",
  validateSearch: (search: Record<string, unknown>): { orgId?: string } => ({
    orgId: typeof search.orgId === "string" ? search.orgId : undefined,
  }),
  component: lazyRouteComponent(() => import("./pages/admin/org/people-page"), "PeopleListPage"),
});

const adminOrgPersonRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org/people/$personId",
  component: lazyRouteComponent(
    () => import("./pages/admin/org/person-detail-page"),
    "PersonDetailPage",
  ),
});

const adminOrgRolesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org/roles",
  component: lazyRouteComponent(() => import("./pages/admin/org/roles-page"), "RolesPage"),
});

const adminOrgProxiesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org/proxies",
  component: lazyRouteComponent(() => import("./pages/admin/org/proxies-page"), "ProxiesPage"),
});

const adminOrgWorkloadRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/org/workload",
  component: lazyRouteComponent(() => import("./pages/admin/org/workload-page"), "WorkloadPage"),
});

// ---- SLA 域管理面（todo-list 任务 8a——后端 S0–S2 已就绪：策略/链 CRUD + 时限详情；
// executions 随 S4、task-deadlines 随 S6 = 50101 降级态） ----
const adminSlaRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/sla",
  component: lazyRouteComponent(() => import("./pages/admin/sla/sla-page"), "SlaPoliciesListPage"),
});

const adminSlaEscalationsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/sla/escalations",
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/escalations-page"),
    "EscalationsListPage",
  ),
});

const adminSlaEscalationEditorRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/sla/escalations/$escalationKey",
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/escalation-editor-page"),
    "EscalationEditorPage",
  ),
});

const adminSlaExecutionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/sla/executions",
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/executions-page"),
    "EscalationExecutionsPage",
  ),
});

const adminSlaDeadlinesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/admin/sla/deadlines",
  component: lazyRouteComponent(
    () => import("./pages/admin/sla/deadlines-page"),
    "SlaDeadlinesPage",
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

// 流程表单工作台（R15——清单 P1 主入口 + 七步硬锁工作台，流程表单设计核心设计 §11.1/§11.2；
// 按节点预览 = 独立页面，工作台按钮跳转——2026-11-16 自侧板拆出）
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

const flowFormPreviewRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/design/flow-forms/$formKey/preview",
  component: lazyRouteComponent(
    () => import("./pages/design/flow-forms/$formKey/preview-page"),
    "FlowFormNodePreviewPage",
  ),
});

// 工作台分区（切片 C8：WB3 发起向导两步页 + WB4 数据查询页；orders 详情 = WB5 批落地）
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

// ---- 消息通知域（todo-list 任务 9b / 设计文档 §4.1——六管理页 + 通知中心）----
// 通知中心 = 工作台/顶栏入口（非 admin 分区）；六管理页 = 消息通知页族（跨页按钮互链）。
const messagesCenterRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages",
  component: lazyRouteComponent(() => import("./pages/messages"), "NotificationCenterPage"),
});

const messagesRulesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/rules",
  component: lazyRouteComponent(() => import("./pages/messages/rules-page"), "RulesListPage"),
});

const messagesRuleEditorRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/rules/$ruleKey",
  component: lazyRouteComponent(
    () => import("./pages/messages/rule-editor-page"),
    "RuleEditorPage",
  ),
});

const messagesTemplatesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/templates",
  component: lazyRouteComponent(
    () => import("./pages/messages/templates-page"),
    "TemplatesListPage",
  ),
});

const messagesTemplateEditorRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/templates/$templateKey",
  component: lazyRouteComponent(
    () => import("./pages/messages/template-editor-page"),
    "TemplateEditorPage",
  ),
});

const messagesChannelsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/channels",
  component: lazyRouteComponent(() => import("./pages/messages/channels-page"), "ChannelsListPage"),
});

const messagesChannelDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/channels/$channelKey",
  component: lazyRouteComponent(
    () => import("./pages/messages/channel-detail-page"),
    "ChannelDetailPage",
  ),
});

const messagesAuditRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/audit",
  component: lazyRouteComponent(() => import("./pages/messages/audit-page"), "AuditListPage"),
});

const messagesAuditDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/audit/$id",
  component: lazyRouteComponent(
    () => import("./pages/messages/audit-detail-page"),
    "AuditDetailPage",
  ),
});

const messagesStatsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/stats",
  component: lazyRouteComponent(() => import("./pages/messages/stats-page"), "MessageStatsPage"),
});

const messagesOutboxRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/messages/outbox",
  component: lazyRouteComponent(() => import("./pages/messages/outbox-page"), "OutboxPage"),
});

export const routeTree = rootRoute.addChildren([
  homeRoute,
  tablesRoute,
  tablesNewRoute,
  tableModelingRoute,
  tablePlansRoute,
  tableLogsRoute,
  adminDictsRoute,
  adminDictDetailRoute,
  adminWoTypesRoute,
  adminWoTypeDetailRoute,
  adminFormWidgetsRoute,
  adminDispatchersRoute,
  adminOrgRoute,
  adminOrgCrewsRoute,
  adminOrgPeopleRoute,
  adminOrgPersonRoute,
  adminOrgRolesRoute,
  adminOrgProxiesRoute,
  adminOrgWorkloadRoute,
  adminSlaRoute,
  adminSlaEscalationsRoute,
  adminSlaEscalationEditorRoute,
  adminSlaExecutionsRoute,
  adminSlaDeadlinesRoute,
  modelingRoute,
  modelingTypeRoute,
  formsRoute,
  formDesignerRoute,
  formPreviewRoute,
  flowFormsRoute,
  flowFormWorkbenchRoute,
  flowFormPreviewRoute,
  workbenchLaunchRoute,
  workbenchLaunchFormRoute,
  workbenchDataQueryRoute,
  workbenchOrderRoute,
  messagesCenterRoute,
  messagesRulesRoute,
  messagesRuleEditorRoute,
  messagesTemplatesRoute,
  messagesTemplateEditorRoute,
  messagesChannelsRoute,
  messagesChannelDetailRoute,
  messagesAuditRoute,
  messagesAuditDetailRoute,
  messagesStatsRoute,
  messagesOutboxRoute,
]);
