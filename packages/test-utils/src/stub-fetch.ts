/**
 * stubFetch 请求桩（AGENTS.md 测试栈裁定：不引 MSW，自研轻桩）。
 *
 * 设计口径：全局替换 fetch，按登记路由应答；未登记请求直接抛错（请求桩不外发——
 * 意外网络访问在测试里必须是错误而非静默）；记录全部调用供断言。
 */

export interface StubRequestRecord {
  method: string;
  url: string;
  body?: unknown;
  /** 请求头（键统一小写，Headers 归一化口径）——幂等键 / 身份头等契约头可断言 */
  headers: Record<string, string>;
}

export interface StubResponse {
  status?: number;
  body?: unknown;
  /** 附加响应头（默认 content-type: application/json） */
  headers?: Record<string, string>;
}

export type StubHandler = (
  url: string,
  init: RequestInit | undefined,
) => StubResponse | Promise<StubResponse>;

export interface StubFetchHandle {
  /** 全部已拦截请求（按序） */
  calls: StubRequestRecord[];
  /** 登记路由：method 精确匹配；path 支持字符串精确 / 前缀（结尾 *）/ RegExp */
  on(method: string, path: string | RegExp, handler: StubHandler): void;
  /** 恢复真实 fetch（afterEach 调用） */
  restore(): void;
}

/** 归一化请求头：优先取 init.headers，其次取 Request 对象自带 headers（openapi-fetch 通道） */
function headersOf(
  input: RequestInfo | URL,
  init: RequestInit | undefined,
): Record<string, string> {
  const source =
    init?.headers ??
    (typeof input !== "string" && !(input instanceof URL) ? input.headers : undefined);
  if (source === undefined) return {};
  const result: Record<string, string> = {};
  new Headers(source).forEach((value, key) => {
    result[key] = value;
  });
  return result;
}

export function stubFetch(): StubFetchHandle {
  const realFetch = globalThis.fetch;
  const calls: StubRequestRecord[] = [];
  const routes: Array<{ method: string; match: (url: string) => boolean; handler: StubHandler }> =
    [];

  globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
    const method = (
      init?.method ?? (typeof input !== "string" && !(input instanceof URL) ? input.method : "GET")
    ).toUpperCase();
    let body: unknown;
    if (typeof init?.body === "string") {
      try {
        body = JSON.parse(init.body);
      } catch {
        body = init.body;
      }
    } else if (typeof input !== "string" && !(input instanceof URL) && input.body !== null) {
      // openapi-fetch 0.17 经 Request 对象调 fetch（C8 批实证坑）——clone 读请求体，
      // 记录为 JSON 对象供断言（解析失败保原文本）
      const raw = await input.clone().text();
      if (raw !== "") {
        try {
          body = JSON.parse(raw);
        } catch {
          body = raw;
        }
      }
    }
    calls.push({ method, url, body, headers: headersOf(input, init) });

    const route = routes.find((r) => r.method === method && r.match(url));
    if (route === undefined) {
      throw new Error(`stubFetch: 未登记的请求 ${method} ${url}（请求桩不外发，请显式登记路由）`);
    }
    const result = await route.handler(url, init);
    const status = result.status ?? 200;
    const payload = result.body === undefined ? "null" : JSON.stringify(result.body);
    return new Response(payload, {
      status,
      headers: { "content-type": "application/json", ...result.headers },
    });
  }) as typeof globalThis.fetch;

  return {
    calls,
    on(method, path, handler) {
      const match =
        path instanceof RegExp
          ? (url: string) => path.test(url)
          : path.endsWith("*")
            ? (url: string) => url.startsWith(path.slice(0, -1))
            : (url: string) => url === path;
      routes.push({ method: method.toUpperCase(), match, handler });
    },
    restore() {
      globalThis.fetch = realFetch;
    },
  };
}
