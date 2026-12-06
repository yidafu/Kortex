// 全链 E2E API 助手（切片 D 扩链批）：信封解包 + X-Actor-Id 逐调用身份切换 + 流程域/工单
// 命令面/SLA 策略面封装。designer-main-path.spec.ts 的 api()/tryGet() 在本文件泛化收编
// （主链路 spec 保持零改动——回归基线纪律，e2e/README.md）。
//
// 契约对齐点（BE-FLOW / 契约面代理合流后核对，偏离即改本文件——spec 侧零散改）：
// - GET  /flow/tasks/todo                     → {code:0, data:TaskPage}；任务条目须含
//   businessKey + taskId 字段（流程域核心设计.md §2.10 端点表：tab/sort/defKeys/keyword/分页）
// - POST /flow/tasks/{taskId}/complete         → body {vote: APPROVE|REJECT, comment, rejectTarget?}；
//   Idempotency-Key 头必填（§2.7 任务操作族；驳回意见必填 = 8.2 强制项）
// - GET  /flow/instances/{businessKey}/timeline → TimelinePage（活动/任务/审批/运维联查）
// - POST /forms/{formKey}/publish              → body {publishConfig: {approvalKey, slaKey}}
//   （FormPublishRequest 发布时声明锁定——契约面批铸造 + 主会话落写入口，design.yaml 既有）
// - POST /sla-policies                         → SlaPolicyUpsert（sla.yaml S0；键冲突 40993）
import type { APIRequestContext } from "@playwright/test";
import { e2eKey } from "./seed";

// 后端端口覆盖（todo 11 P0-1 批——宿主 8080 占用时的 E2E 裸跑通道；缺省 8080 零行为变化）
// E2E_BACKEND_PORT 与 playwright.config webServer 同源——2026-11-25 实证：只设 PORT 时探针
// 仍打 8080 残留进程（beforeAll 60s 超时三连红），helper 缺省须随 PORT 对齐
const API =
  process.env.E2E_BACKEND_URL ?? `http://127.0.0.1:${process.env.E2E_BACKEND_PORT ?? "8080"}/api`;

/** 审批种子模板 defKey（FlowApprovalSeed FlowProperties.defKey 缺省 std-approval——合流对齐） */
export const SEED_APPROVAL_DEF_KEY = process.env.E2E_APPROVAL_DEF_KEY ?? "std-approval";
/** 审批人（V13 dev 种子人员 demo-alice 演示·调度员甲 ACTIVE——种子模板审批人以其落地形态为准） */
export const SEED_APPROVER = process.env.E2E_SEED_APPROVER ?? "demo-alice";
/** 处置人（V13 dev 种子 demo-bob——接单/办结/转派操作主体） */
export const SEED_HANDLER = process.env.E2E_SEED_HANDLER ?? "demo-bob";

export interface FieldIssue {
  field: string;
  message: string;
}

/** 信封错误（code≠0 且不在容忍集——fail-fast；issues 随 422 校验面携带） */
export class ApiEnvelopeError extends Error {
  readonly code: number;
  readonly issues: readonly FieldIssue[];

  constructor(
    method: string,
    path: string,
    code: number,
    message: string,
    issues: readonly FieldIssue[] = [],
  ) {
    const issueText =
      issues.length > 0
        ? ` issues=${issues.map((issue) => `${issue.field}:${issue.message}`).join("; ")}`
        : "";
    super(`API ${method} ${path} → ${code} ${message}${issueText}`);
    this.name = "ApiEnvelopeError";
    this.code = code;
    this.issues = issues;
  }
}

export interface ApiCallOptions {
  data?: unknown;
  /** 逐调用身份（X-Actor-Id）；缺省 SYSTEM（主数据解析豁免键） */
  actor?: string;
  /** 容忍错误码集（命中时不抛、原 data 透传——真幂等前置的 belt-and-braces 档） */
  tolerate?: readonly number[];
  /** Idempotency-Key 头（发起/任务完成等写操作必填——common.yaml 平台公共参数） */
  idempotencyKey?: string;
}

interface Envelope<T> {
  code: number;
  message?: string;
  data: T;
  issues?: readonly FieldIssue[];
}

/** 信封响应解析（非 JSON 响应 = 路由未挂/网关层错——抛裸错带 HTTP 状态，供就绪探测分诊） */
async function parseEnvelope<T>(
  response: Awaited<ReturnType<APIRequestContext["fetch"]>>,
): Promise<Envelope<T>> {
  const status = response.status();
  const text = await response.text();
  let body: unknown;
  try {
    body = JSON.parse(text);
  } catch {
    throw new Error(`API 响应非 JSON 信封（HTTP ${status}）：${text.slice(0, 200)}`);
  }
  return body as Envelope<T>;
}

/** 信封解包 API 调用（code≠0 且不在容忍集即抛 ApiEnvelopeError——前置 fail-fast 纪律） */
export async function apiCall<T>(
  request: APIRequestContext,
  method: "GET" | "POST" | "PUT" | "DELETE",
  path: string,
  options: ApiCallOptions = {},
): Promise<T> {
  const { data, actor = "SYSTEM", tolerate = [], idempotencyKey } = options;
  const headers: Record<string, string> = { "X-Actor-Id": actor };
  if (idempotencyKey !== undefined) headers["Idempotency-Key"] = idempotencyKey;
  const response = await request.fetch(`${API}${path}`, { method, data, headers });
  const body = await parseEnvelope<T>(response);
  if (body.code !== 0 && !tolerate.includes(body.code)) {
    throw new ApiEnvelopeError(
      method,
      path,
      body.code,
      body.message ?? "(no message)",
      body.issues,
    );
  }
  return body.data;
}

/** 只读探测（信封 code≠0 → null——存在性检查用；主链路 tryGet 泛化档） */
export async function tryGet<T>(
  request: APIRequestContext,
  path: string,
  actor = "SYSTEM",
): Promise<T | null> {
  const response = await request.fetch(`${API}${path}`, {
    headers: { "X-Actor-Id": actor },
  });
  const text = await response.text();
  if (text === "") return null; // 200 空体 = 信封 data null 通道（WoTypeBoundForm 未绑定实证位）
  return (JSON.parse(text) as { code: number; data: T }).code === 0
    ? (JSON.parse(text) as { code: number; data: T }).data
    : null;
}

/** 幂等键生成（发起/complete 等写命令头；格式不限——maxLength 64） */
// 2026-11-15 审查批次 3：改用确定性种子，去掉 Math.random 使同类失败可按 E2E_RUN_ID 复现。
export function idemKey(tag: string): string {
  return e2eKey(tag);
}

/* ---------- 工单命令面（runtime.yaml /form-data 族） ---------- */

export interface OrderMutationResult {
  businessKey: string;
  docVersion: number;
  status: string;
  decisionId?: number | null;
  assigneeKey?: string | null;
  poolKey?: string | null;
}

export interface OrderDetail {
  businessKey: string;
  formKey: string;
  status: string;
  handlerActor?: string | null;
  startedBy?: string | null;
  deadlineAt?: string | null;
  closeReason?: string | null;
  completedAt?: string | null;
  deadline?: {
    deadlineMark?: string;
    conclusion?: string;
    escalated?: boolean;
    status?: string;
  } | null;
}

/** API 直建单（R11 提交管线入口——第二单/超期单前置资产；UI 建单走 WB3 主链步） */
export async function createOrderViaApi(
  request: APIRequestContext,
  body: {
    formKey: string;
    payload: Record<string, unknown>;
    title: string;
    priority?: string;
    deadlineAt?: string;
  },
  actor = "SYSTEM",
): Promise<OrderMutationResult> {
  return apiCall<OrderMutationResult>(request, "POST", "/form-data", {
    data: body,
    actor,
    idempotencyKey: idemKey("create"),
  });
}

export interface ActionResult {
  businessKey: string;
  fromStatus: string;
  toStatus: string;
  eventId: string;
  assigneeKey?: string | null;
  poolKey?: string | null;
}

/** 工单状态命令（ACCEPT/DISPATCH/CLOSE/CANCEL…——非法迁移 40901、终态不可变） */
export async function postOrderAction(
  request: APIRequestContext,
  businessKey: string,
  body: {
    action: string;
    reason?: string;
    targetHandlerActor?: string;
    targetPoolKey?: string;
    closeReason?: string;
  },
  actor = "SYSTEM",
): Promise<ActionResult> {
  return apiCall<ActionResult>(request, "POST", `/form-data/${businessKey}/actions`, {
    data: body,
    actor,
    idempotencyKey: idemKey(`action-${body.action}`),
  });
}

/** 单据详情（无可见域过滤——任一 actor 可按 businessKey 读，断言通道；
 * order 段字段上提平铺——helper 断言面单源） */
export async function getOrderDetail(
  request: APIRequestContext,
  businessKey: string,
  actor = "SYSTEM",
): Promise<OrderDetail> {
  const detail = await apiCall<OrderDetail & { order?: OrderDetail }>(
    request,
    "GET",
    `/form-data/${businessKey}`,
    { actor },
  );
  return { ...detail, ...(detail.order ?? {}) };
}

/** 单据列表条目（列表投影——deadlineFilter 命中 / overdue 布尔断言源） */
export interface OrderListEntry {
  businessKey: string;
  status: string;
  overdue?: boolean;
  deadlineMark?: string;
}

/** 状态轮询（审批→派单为 outbox 异步链——终态前短轮询；超时抛最后观测态） */
export async function waitForOrderStatus(
  request: APIRequestContext,
  businessKey: string,
  expected: readonly string[],
  timeoutMs = 20_000,
  actor = "SYSTEM",
): Promise<string> {
  const deadline = Date.now() + timeoutMs;
  let last = "(unread)";
  while (Date.now() < deadline) {
    try {
      last = (await getOrderDetail(request, businessKey, actor)).status;
    } catch (err) {
      last = `(poll error: ${err instanceof Error ? err.message : String(err)})`;
    }
    if (expected.includes(last)) return last;
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(
    `状态等待超时（${timeoutMs}ms）：${businessKey} 期望 [${expected.join("|")}] 实际 ${last}`,
  );
}

/* ---------- 流程域任务面（/flow 族——契约对齐点，见文件头） ---------- */

export interface FlowTaskEntry {
  taskId: string;
  businessKey?: string;
  nodeKey?: string;
  [key: string]: unknown;
}

/** 闸位行清单（§4.11.13-六读面——GET /form-data/{bk}/gates；todo 11 P0-1） */
export interface GateEntry {
  gateId: string;
  businessKey: string;
  gate: string;
  defKey: string;
  approvalInstanceId: string;
  submitDocVersion: number;
  status: string;
  decidedBy?: string | null;
  comment?: string | null;
}

export async function getOrderGates(
  request: APIRequestContext,
  businessKey: string,
  actor = "SYSTEM",
): Promise<GateEntry[]> {
  return apiCall<GateEntry[]>(request, "GET", `/form-data/${businessKey}/gates`, { actor });
}

/** 闸位行状态轮询（结论为引擎 outbox → 网桥异步链——短轮询至期望态） */
export async function waitForOrderGatesStatus(
  request: APIRequestContext,
  businessKey: string,
  expected: readonly string[],
  timeoutMs = 20_000,
): Promise<GateEntry[]> {
  const deadline = Date.now() + timeoutMs;
  let last = "(none)";
  let snapshot: GateEntry[] = [];
  while (Date.now() < deadline) {
    snapshot = await getOrderGates(request, businessKey);
    last = snapshot.map((gate) => gate.status).join(",") || "(none)";
    if (snapshot.some((gate) => expected.includes(gate.status))) return snapshot;
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(
    `闸位状态等待超时（${timeoutMs}ms）：${businessKey} 期望 [${expected.join("|")}] 实际 [${last}]`,
  );
}

/** 流程域就绪断言（BE-FLOW 已合流）：GET /flow/tasks/todo 信封必须 code=0。
 * 旧实现把 404 / 非 JSON / 网络异常一律折叠成 ready:false，供 beforeAll 整组 test.skip——
 * 任何单点抖动都会让全链 9 段「N skipped / exit 0」假绿，违反 AGENTS.md「无静默跳过」。
 * 现在异常直接冒泡、非零信封显式抛错：前置不成立即让门禁红。
 * SYSTEM 身份恒可解析（豁免主数据——ActorResolutionFilter 固定系统快照），无任务 = 合法空页 code 0。 */
export async function probeFlowReadiness(request: APIRequestContext): Promise<void> {
  const response = await request.fetch(`${API}/flow/tasks/todo?page=1&size=1`, {
    headers: { "X-Actor-Id": "SYSTEM" },
  });
  const body = await parseEnvelope<unknown>(response);
  if (body.code !== 0) {
    throw new Error(`flow todo 端点已挂载但信封 code=${body.code}（全链 E2E 前置失败）`);
  }
}

/** 按 businessKey 检索审批任务（待办轮询——审批任务创建为引擎停靠同步写，容短暂延迟） */
export async function findFlowTask(
  request: APIRequestContext,
  actor: string,
  businessKey: string,
  timeoutMs = 15_000,
): Promise<FlowTaskEntry> {
  const deadline = Date.now() + timeoutMs;
  let seen = 0;
  while (Date.now() < deadline) {
    const page = await apiCall<{ items?: FlowTaskEntry[] }>(
      request,
      "GET",
      `/flow/tasks/todo?page=1&size=50`,
      { actor },
    );
    const items = page.items ?? [];
    seen = items.length;
    const hit = items.find((task) => task.businessKey === businessKey);
    if (hit !== undefined) return hit;
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error(
    `待办中未找到审批任务：actor=${actor} businessKey=${businessKey}（待办共 ${seen} 条，超时 ${timeoutMs}ms）`,
  );
}

/** 任务完成（vote = APPROVE|REJECT；驳回意见必填——8.2 强制项；Idempotency-Key 必填） */
export async function flowComplete(
  request: APIRequestContext,
  actor: string,
  taskId: string,
  vote: "APPROVE" | "REJECT",
  comment: string,
): Promise<unknown> {
  return apiCall<unknown>(request, "POST", `/flow/tasks/${taskId}/complete`, {
    data: { vote, comment },
    actor,
    idempotencyKey: idemKey(`complete-${taskId}`),
  });
}

/** 实例轨迹（活动/任务/审批联查——审批轨迹断言源） */
export async function flowTimeline(
  request: APIRequestContext,
  businessKey: string,
  actor = "SYSTEM",
): Promise<{ items?: unknown[] }> {
  return apiCall<{ items?: unknown[] }>(
    request,
    "GET",
    `/flow/instances/${businessKey}/timeline?page=1&size=50`,
    { actor },
  );
}

/* ---------- SLA 策略面（sla.yaml S0——超期断言支资产） ---------- */

export interface SlaPolicyUpsert {
  slaKey: string;
  name: string;
  enabled?: boolean;
  tto: { type: "DURATION" | "AT"; duration?: string; at?: string };
  ttr: { type: "DURATION" | "ABSOLUTE"; duration?: string };
  /** D26③ 暂停规则——spec 必填三键（缺省注入 {suspended:true, delegate:false, waiting:false}） */
  pause?: { suspended: boolean; delegate: boolean; waiting: boolean };
  ttoBreachAction?: "REMIND" | "ESCALATION" | "AUTO_ASSIGN" | "RECALL_REDISPATCH";
}

/** SLA 策略创建（TTO 拒 ABSOLUTE / TTR 拒 AT——分侧值域校验 422 段；键冲突 40993 容忍复用） */
export async function createSlaPolicy(
  request: APIRequestContext,
  policy: SlaPolicyUpsert,
): Promise<unknown> {
  return apiCall<unknown>(request, "POST", "/sla-policies", {
    data: {
      ...policy,
      pause: policy.pause ?? { suspended: true, delegate: false, waiting: false },
    },
    tolerate: [40993],
  });
}
