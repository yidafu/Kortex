// runtime 域（/form-data 族）前端消费门面（WB3/WB4——工单工作台读面 §4-1 端点消费单点）。
//
// 边界注记（挂账）：@kortex/api-client 公共面 exports 仅 "."（createKortexClient 泛型钉
// design paths），runtime 契约类型未进公共导出面——本批禁改 api-client，落 apps 侧薄门面：
// 运行时行为（信封解包中间件 / ApiError / openapi-fetch）完全复用 createKortexClient（域无关），
// 类型面经 type-only 相对路径直引 gen/runtime.d.ts（生成物入库走 diff 门禁，单一出处不重抄）。
// 后续批 api-client 增 runtime 导出面（paths/components re-export 或 createRuntimeClient）
// 后本文件相对导入收编。
//
// 422 字段级明细承载：api-client 信封中间件抛 ApiError 时只带 message/messageKey（data 段
// issues 不可达，本批禁改）——故经 fetchImpl 注入位包一层 422 捕获（clone 读信封 data 数组），
// 提交失败支路 takeFieldIssues() 取走回显（渲染器 setFieldErrors 形态）。
// X-Actor-Id：runtime 域端点契约必携身份头（W4 ActorResolution 消费；auth 面落码前最小载体
// = localStorage 开发档，缺省 dev-user，AppShell 头像弹框设置——挂账：登录态接入后收编）。
import { ApiError, createKortexClient } from "@kortex/api-client";
import type { components } from "../../../../../packages/api-client/src/gen/runtime";
import {
  ACTOR_STORAGE_KEY,
  DEFAULT_DEV_ACTOR,
  currentActorId,
  setDevActorId,
} from "../../lib/actor";

// 身份载体实现上收 app 级 lib/actor（AppShell 头像同消费）——本文件出口原样保留（消费位零改动）。
export { ACTOR_STORAGE_KEY, DEFAULT_DEV_ACTOR, currentActorId, setDevActorId };

export type RuntimeComponents = components;
export type FormDataPage = components["schemas"]["FormDataPage"];
export type FormDataListEntry = components["schemas"]["FormDataListEntry"];
export type FormDataSubmitRequest = components["schemas"]["FormDataSubmitRequest"];
export type FormDataMutationResult = components["schemas"]["FormDataMutationResult"];
export type WoPriority = components["schemas"]["WoPriority"];
export type DraftPage = components["schemas"]["DraftPage"];
export type DraftRow = components["schemas"]["DraftRow"];
export type DraftDocument = components["schemas"]["DraftDocument"];
export type DraftSaveRequest = components["schemas"]["DraftSaveRequest"];
export type DataSchema = components["schemas"]["DataSchema"];
export type DataSchemaColumn = components["schemas"]["DataSchemaColumn"];
export type DataRowCondition = components["schemas"]["DataRowCondition"];
export type DataRowsQueryRequest = components["schemas"]["DataRowsQueryRequest"];
export type DataRowsPage = components["schemas"]["DataRowsPage"];
export type DataRow = components["schemas"]["DataRow"];
export type WorkOrderStatus = components["schemas"]["WorkOrderStatus"];
export type FormDataDetail = components["schemas"]["FormDataDetail"];
export type OrderSegment = components["schemas"]["OrderSegment"];
export type DeadlineSegment = components["schemas"]["DeadlineSegment"];
export type OperationFlags = components["schemas"]["OperationFlags"];
export type FlowSegment = components["schemas"]["FlowSegment"];
export type RenderPackageSegment = components["schemas"]["RenderPackageSegment"];
export type DeadlineMark = components["schemas"]["DeadlineMark"];
export type TransitionPage = components["schemas"]["TransitionPage"];
export type TransitionEntry = components["schemas"]["TransitionEntry"];
export type GateView = components["schemas"]["GateView"];
export type VersionMeta = components["schemas"]["VersionMeta"];
export type WorkOrderActionRequest = components["schemas"]["WorkOrderActionRequest"];
export type WorkOrderActionResult = components["schemas"]["WorkOrderActionResult"];

/** 校验失败字段级明细（信封 data 段形态——kortex-common FieldIssue 同构） */
export interface FieldIssue {
  field: string;
  message: string;
}

let capturedIssues: FieldIssue[] = [];

/** 422 字段明细取走（消费即清——提交失败支路一次性读取） */
export function takeFieldIssues(): FieldIssue[] {
  const out = capturedIssues;
  capturedIssues = [];
  return out;
}

/** 422 响应字段明细捕获（fetch 包装；委托调用时取 globalThis.fetch——测试桩替换后仍生效） */
const issueCaptureFetch: typeof fetch = async (input, init) => {
  const response = await globalThis.fetch(input, init);
  if (response.status === 422) {
    try {
      const body = (await response.clone().json()) as { data?: unknown };
      if (Array.isArray(body.data)) {
        capturedIssues = (body.data as FieldIssue[]).filter(
          (item) => typeof item?.field === "string" && typeof item?.message === "string",
        );
      }
    } catch {
      // 非信封体（裸 422）忽略——明细缺位只降级 message 直显
    }
  }
  return response;
};

/** openapi-fetch 客户端结构面（loose 边界只留本文件一处——§6-4 收窄纪律） */
interface LooseClient {
  /** 中间件注册（openapi-fetch use——测试请求捕获 / 宿主扩展位） */
  use(middleware: unknown): void;
  GET(
    url: string,
    init?: { params?: { query?: Record<string, unknown>; header?: Record<string, string> } },
  ): Promise<{ data?: unknown; error?: unknown }>;
  POST(
    url: string,
    init?: {
      params?: { query?: Record<string, unknown>; header?: Record<string, string> };
      body?: unknown;
    },
  ): Promise<{ data?: unknown; error?: unknown }>;
  PUT(
    url: string,
    init?: {
      params?: { query?: Record<string, unknown>; header?: Record<string, string> };
      body?: unknown;
    },
  ): Promise<{ data?: unknown; error?: unknown }>;
  DELETE(
    url: string,
    init?: { params?: { header?: Record<string, string> } },
  ): Promise<{ data?: unknown; error?: unknown }>;
}

const client = createKortexClient("/api", issueCaptureFetch) as unknown as LooseClient;

/**
 * 客户端实例出口（openapi-fetch 中间件面——测试请求捕获 / 宿主级中间件扩展位；
 * 不替代本文件端点包装，仅暴露既有实例）。
 */
export const runtimeClient = client;

function actorHeaders(extra?: Record<string, string>): Record<string, string> {
  return { "X-Actor-Id": currentActorId(), ...extra };
}

function of<T>(value: unknown): T {
  return value as T;
}

/* ---------- 单据列表 / 创建（WB3 速览 + 提交） ---------- */

export interface OrderListQuery {
  scope?: "MINE" | "POOL" | "DEPT" | "HANDLED";
  formKey?: string;
  startedBy?: "mine";
  handlerActor?: string;
  woTypeCode?: string;
  docStatus?: WorkOrderStatus;
  deadlineFilter?: "UPCOMING" | "BREACHED" | "OVERDUE";
  keyword?: string;
  page?: number;
  size?: number;
}

export async function listOrders(query: OrderListQuery): Promise<FormDataPage> {
  const { data } = await client.GET("/form-data", {
    params: { query: { ...query }, header: actorHeaders() },
  });
  return of<FormDataPage>(data);
}

export async function createOrder(
  body: FormDataSubmitRequest,
  idempotencyKey: string,
): Promise<FormDataMutationResult> {
  const { data } = await client.POST("/form-data", {
    body,
    params: { header: actorHeaders({ "Idempotency-Key": idempotencyKey }) },
  });
  return of<FormDataMutationResult>(data);
}

/**
 * 单据详情聚合（WB5——§4-1 键族 ["order-detail", businessKey]；六段 order / formData /
 * renderPackage / deadline / operations / flow，段级降级语义随 runtime.yaml spec 行）。
 * 不存在 / 越权同码 40490（防枚举）——消费位以 ApiError.code 404xx 判 notFound 支路。
 */
export async function getOrderDetail(businessKey: string): Promise<FormDataDetail> {
  const { data } = await client.GET(`/form-data/${encodeURIComponent(businessKey)}`, {
    params: { header: actorHeaders() },
  });
  return of<FormDataDetail>(data);
}

/** 详情 404 族判定（业务码 404xx——单据缺 / 快照缺 / 草稿缺同段位） */
export function isNotFound(err: unknown): boolean {
  return err instanceof ApiError && err.code >= 40400 && err.code < 40500;
}

/* ---------- 工单状态命令（WB5 动作矩阵——R11 状态机执行器） ---------- */

/** 幂等键（状态命令必填——common.yaml 平台公共参数；会话内随机 UUID 即可） */
function actionIdemKey(): string {
  return typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `act-${Date.now()}`;
}

/** 工单状态命令（CAS + 迁移日志 + outbox 同事务——非法迁移 40901 / 资格 40302 / 闸互斥 40928） */
export async function postOrderAction(
  businessKey: string,
  body: WorkOrderActionRequest,
): Promise<WorkOrderActionResult> {
  const { data } = await client.POST(`/form-data/${encodeURIComponent(businessKey)}/actions`, {
    body,
    params: { header: actorHeaders({ "Idempotency-Key": actionIdemKey() }) },
  });
  return of<WorkOrderActionResult>(data);
}

/** 更新单据（处置上报等 PROCESSING 编辑时点——幂等 → 权威复核 → 校验管线 → 快照写） */
export async function updateOrder(
  businessKey: string,
  body: FormDataSubmitRequest,
  idempotencyKey: string,
): Promise<FormDataMutationResult> {
  const { data } = await client.PUT(`/form-data/${encodeURIComponent(businessKey)}`, {
    body,
    params: { header: actorHeaders({ "Idempotency-Key": idempotencyKey }) },
  });
  return of<FormDataMutationResult>(data);
}

/* ---------- 草稿（WB3 30s 暂存 / 反查恢复 / 草稿箱） ---------- */

export async function listDrafts(query: {
  formKey?: string;
  page?: number;
  size?: number;
}): Promise<DraftPage> {
  const { data } = await client.GET("/form-data/drafts", {
    params: { query: { ...query }, header: actorHeaders() },
  });
  return of<DraftPage>(data);
}

export async function getDraft(draftId: string): Promise<DraftDocument> {
  const { data } = await client.GET(`/form-data/drafts/${encodeURIComponent(draftId)}`, {
    params: { header: actorHeaders() },
  });
  return of<DraftDocument>(data);
}

export async function createDraft(body: DraftSaveRequest): Promise<DraftRow> {
  const { data } = await client.POST("/form-data/drafts", {
    body,
    params: { header: actorHeaders() },
  });
  return of<DraftRow>(data);
}

export async function updateDraft(draftId: string, body: DraftSaveRequest): Promise<DraftRow> {
  const { data } = await client.PUT(`/form-data/drafts/${encodeURIComponent(draftId)}`, {
    body,
    params: { header: actorHeaders() },
  });
  return of<DraftRow>(data);
}

export async function deleteDraft(draftId: string): Promise<void> {
  await client.DELETE(`/form-data/drafts/${encodeURIComponent(draftId)}`, {
    params: { header: actorHeaders() },
  });
}

/* ---------- 详情子资源（页签面：状态轨迹 / 闸位 / 数据版本） ---------- */

/** 状态迁移时间线（kx_wo_transition 按 seq 升序分页） */
export async function listOrderTransitions(
  businessKey: string,
  page = 1,
  size = 50,
): Promise<TransitionPage> {
  const { data } = await client.GET(`/form-data/${encodeURIComponent(businessKey)}/transitions`, {
    params: { query: { page, size }, header: actorHeaders() },
  });
  return of<TransitionPage>(data);
}

/** 闸位行清单（在途/历史全量 create_time 升序；40490 单据缺） */
export async function listOrderGates(businessKey: string): Promise<GateView[]> {
  const { data } = await client.GET(`/form-data/${encodeURIComponent(businessKey)}/gates`, {
    params: { header: actorHeaders() },
  });
  return of<GateView[]>(data ?? []);
}

/** 版本元数据列表（docVersion 升序；未知单据空数组不 404） */
export async function listOrderVersions(businessKey: string): Promise<VersionMeta[]> {
  const { data } = await client.GET(`/form-data/${encodeURIComponent(businessKey)}/versions`, {
    params: { header: actorHeaders() },
  });
  return of<VersionMeta[]>(data ?? []);
}

/* ---------- 数据查询面（WB4 schema + 行查询） ---------- */

export async function getTableSchema(tableName: string): Promise<DataSchema> {
  const { data } = await client.GET(`/form-data/tables/${encodeURIComponent(tableName)}/schema`, {
    params: { header: actorHeaders() },
  });
  return of<DataSchema>(data);
}

export async function queryTableRows(
  tableName: string,
  page: number,
  size: number,
  body: DataRowsQueryRequest,
): Promise<DataRowsPage> {
  const { data } = await client.POST(
    `/form-data/tables/${encodeURIComponent(tableName)}/rows/query`,
    { body, params: { query: { page, size }, header: actorHeaders() } },
  );
  return of<DataRowsPage>(data);
}

/** 422 族判定（提交校验失败 → issues 字段级回显支路） */
export function isValidationError(err: unknown): err is ApiError {
  return err instanceof ApiError && err.code >= 42200 && err.code < 42300;
}
