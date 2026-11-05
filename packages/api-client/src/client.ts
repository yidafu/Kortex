import createClient from "openapi-fetch";
import type { paths } from "./gen/design";

/** 生成物（openapi-typescript，contract:gen 产物入库走 diff 门禁）导出的路径类型 */
export type { paths, components } from "./gen/design";

/** 平台业务错误（错误信封解包产物；httpStatus = 线上 HTTP 状态，code = 五位业务码） */
export class ApiError extends Error {
  readonly httpStatus: number;
  readonly code: number;
  readonly messageKey?: string;

  constructor(httpStatus: number, code: number, message: string, messageKey?: string) {
    super(message);
    this.name = "ApiError";
    this.httpStatus = httpStatus;
    this.code = code;
    this.messageKey = messageKey;
  }
}

/**
 * 契约客户端：openapi-fetch + 统一信封解包。
 * 线格式 {code,message,data,traceId}（成功信封由后端信封 converter 平台级包装，spec 不逐端点包裹）——
 * onResponse 中间件解包：code≠0 抛 ApiError；code=0 以 data 重写响应体，调用侧类型即 spec "数据面"。
 */
export function createKortexClient(baseUrl = "") {
  const client = createClient<paths>({ baseUrl });
  client.use({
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
        throw new ApiError(response.status, envelope.code, envelope.message, envelope.messageKey);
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

export type KortexClient = ReturnType<typeof createKortexClient>;
