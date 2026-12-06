import createClient from "openapi-fetch";
import type { paths } from "./gen/design";

/** 生成物（openapi-typescript，contract:gen 产物入库走 diff 门禁）导出的路径类型 */
export type { paths, components } from "./gen/design";
// 多域类型面（R8 多域契约切片——各域 d.ts 同构导出 paths/components，域前缀别名防同名冲突）：
export type { paths as dispatchPaths, components as dispatchComponents } from "./gen/dispatch";

/** 校验失败字段级明细单项（common.yaml FieldIssue 同构——42201 信封 data 承载） */
export type ApiFieldIssue = { field: string; message: string };

/** 平台业务错误（错误信封解包产物；httpStatus = 线上 HTTP 状态，code = 五位业务码） */
export class ApiError extends Error {
  readonly httpStatus: number;
  readonly code: number;
  readonly messageKey?: string;
  /** 42201 字段级明细（其余错误码为空——调用侧可据此逐字段/逐节点回显） */
  readonly issues: readonly ApiFieldIssue[];

  constructor(
    httpStatus: number,
    code: number,
    message: string,
    messageKey?: string,
    issues: readonly ApiFieldIssue[] = [],
  ) {
    super(message);
    this.name = "ApiError";
    this.httpStatus = httpStatus;
    this.code = code;
    this.messageKey = messageKey;
    this.issues = issues;
  }
}

/** 信封 data → 字段级明细（形态守卫：仅收 {field,message} 双字符串项，其余静默丢弃） */
function parseFieldIssues(data: unknown): ApiFieldIssue[] {
  if (!Array.isArray(data)) return [];
  return data.flatMap((item) => {
    if (item === null || typeof item !== "object") return [];
    const { field, message } = item as { field?: unknown; message?: unknown };
    return typeof field === "string" && typeof message === "string" ? [{ field, message }] : [];
  });
}

/**
 * 操作人身份供给器（X-Actor-Id 头集中注入——auth 面落码前开发档载体；登录态接入后收编）。
 * 宿主（apps/web）装配一次 `setActorIdProvider(currentActorId)`，本包所有域客户端全量生效——
 * 此前只有 workbench runtime-client 逐请求带身份头，design/admin 各页客户端匿名请求，
 * 后端 ActorContext.require() 端点一律 40101/HTTP 401（2026-11-16 头像设置 actor-id 批实证）。
 * 包级模块态而非 createKortexClient 形参：17 个调用点零改动全量覆盖（form-runtime 渲染器
 * 包内客户端同受益）；每次请求实时求值（头像切换后既有客户端实例无需重建）。
 */
type ActorIdProvider = () => string | null | undefined;
let actorIdProvider: ActorIdProvider | undefined;

/** 登记身份供给器（传 undefined 撤销——回到匿名缺省；测试隔离用） */
export function setActorIdProvider(provider: ActorIdProvider | undefined): void {
  actorIdProvider = provider;
}

/**
 * 契约客户端：openapi-fetch + 统一信封解包 + X-Actor-Id 集中注入。
 * 线格式 {code,message,data,traceId}（成功信封由后端信封 converter 平台级包装，spec 不逐端点包裹）——
 * onResponse 中间件解包：code≠0 抛 ApiError；code=0 以 data 重写响应体，调用侧类型即 spec "数据面"。
 */
export function createKortexClient<
  /** 域路径类型（openapi-fetch Client<Paths extends {}> 同构——缺省 design 域；跨域消费传各域 paths，如 dispatchPaths） */
  DomainPaths extends object = paths,
>(baseUrl = "", fetchImpl?: typeof globalThis.fetch) {
  // baseUrl 相对形态（"/api"）按 location.origin 绝对化——openapi-fetch 在 fetch 之前
  // new Request(url)（实证：undici Request 不接受无 base 的相对 URL，浏览器才有 document base）；
  // fetchImpl 缺省 = 每次请求时取 globalThis.fetch（惰性求值——测试桩替换后仍生效）。
  const resolvedBaseUrl =
    baseUrl.startsWith("/") && globalThis.location !== undefined
      ? `${globalThis.location.origin}${baseUrl}`
      : baseUrl;
  const runtimeFetch: typeof globalThis.fetch =
    fetchImpl ?? ((input, init) => globalThis.fetch(input, init));
  const client = createClient<DomainPaths>({ baseUrl: resolvedBaseUrl, fetch: runtimeFetch });
  client.use({
    onRequest({ request }) {
      // 身份头注入：供给器缺位/空白不加头（匿名档——空白经 fetch 规范裁剪会落成空值头）；
      // 显式携带的 per-request 头优先不覆写
      const actorId = actorIdProvider?.()?.trim() ?? "";
      if (actorId !== "" && !request.headers.has("X-Actor-Id")) {
        request.headers.set("X-Actor-Id", actorId);
      }
    },
    async onResponse({ response }) {
      const contentType = response.headers.get("content-type") ?? "";
      if (!contentType.includes("application/json")) return undefined;
      const body: unknown = await response
        .clone()
        .json()
        .catch(() => undefined);
      if (body === null || typeof body !== "object" || !("code" in body)) return undefined;
      const envelope = body as {
        code: number;
        message: string;
        data?: unknown;
        messageKey?: string;
      };
      if (envelope.code !== 0) {
        throw new ApiError(
          response.status,
          envelope.code,
          envelope.message,
          envelope.messageKey,
          parseFieldIssues(envelope.data),
        );
      }
      return new Response(JSON.stringify(envelope.data ?? null), {
        status: response.status,
        statusText: response.statusText,
        headers: response.headers,
      });
    },
  });
  return client;
}

/** 平台客户端类型（缺省 design 域形——跨域消费以 createKortexClient<域Paths> 派生同构形） */
export type KortexClient = ReturnType<typeof createKortexClient>;
