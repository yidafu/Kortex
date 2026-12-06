import { afterEach, describe, expect, it } from "vitest";
import { ApiError, createKortexClient, setActorIdProvider } from "./client";

// 身份供给器为包级模块态——每用例后撤销，防跨文件泄漏（各 describe 亦可显式设缺省）
afterEach(() => {
  setActorIdProvider(undefined);
});

// 信封解包中间件的直测（此前 packages/api-client 无 vitest project → 该公共面零直测）：
// 用注入的 fetchImpl 造线格式响应，断言解包后的 data / 错误字段 / 不解包支路。
type ProbeClient = {
  GET(url: string): Promise<{ data?: unknown; error?: unknown; response: Response }>;
};

function probe(fetchImpl: typeof globalThis.fetch): ProbeClient {
  return createKortexClient("http://local.test", fetchImpl) as unknown as ProbeClient;
}

function envelope(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  });
}

describe("createKortexClient 统一信封解包", () => {
  it("code=0 成功信封解包为 data，且保留 HTTP 状态", async () => {
    let calls = 0;
    const result = await probe(async () => {
      calls += 1;
      return envelope({ code: 0, message: "OK", data: { formKey: "w1" }, traceId: "t" });
    }).GET("/probe");
    expect(calls).toBe(1);
    expect(result.data).toEqual({ formKey: "w1" });
    expect(result.response.status).toBe(200);
  });

  it("code≠0 抛 ApiError，带齐状态码 / 业务码 / 消息 / 文案键", async () => {
    const thrown = await probe(async () =>
      envelope(
        {
          code: 42201,
          message: "字段校验失败",
          data: null,
          traceId: "t",
          messageKey: "form.invalid",
        },
        422,
      ),
    )
      .GET("/probe")
      .catch((error: unknown) => error);
    expect(thrown).toBeInstanceOf(ApiError);
    expect(thrown).toMatchObject({
      name: "ApiError",
      httpStatus: 422,
      code: 42201,
      message: "字段校验失败",
      messageKey: "form.invalid",
    });
  });

  it("成功信封缺 data 解包为 null，不把信封整体当数据面", async () => {
    const result = await probe(async () => envelope({ code: 0, message: "OK", traceId: "t" })).GET(
      "/probe",
    );
    expect(result.data).toBeNull();
  });

  it("无 code 字段的裸 JSON 不解包（原样透传）", async () => {
    const bare = await probe(async () => envelope({ hello: "world" })).GET("/probe");
    expect(bare.data).toEqual({ hello: "world" });
  });

  it("未注入 fetchImpl 时惰性取 globalThis.fetch（测试桩替换后仍生效）", async () => {
    const original = globalThis.fetch;
    globalThis.fetch = async () =>
      envelope({ code: 0, message: "OK", data: { ok: true }, traceId: "t" });
    try {
      const client = createKortexClient("http://local.test") as unknown as ProbeClient;
      const result = await client.GET("/probe");
      expect(result.data).toEqual({ ok: true });
    } finally {
      // 全局桩统一在 finally 恢复——断言先失败也不污染后续用例
      globalThis.fetch = original;
    }
  });

  it("业务错误信封缺 messageKey 时该字段缺省，错误码仍可判定", async () => {
    const thrown = await probe(async () =>
      envelope({ code: 40401, message: "未登录", data: null, traceId: "t" }, 401),
    )
      .GET("/probe")
      .catch((error: unknown) => error);
    expect(thrown).toBeInstanceOf(ApiError);
    expect((thrown as ApiError).messageKey).toBeUndefined();
    expect((thrown as ApiError).code).toBe(40401);
    expect((thrown as ApiError).httpStatus).toBe(401);
  });

  it("42201 字段级明细随 ApiError.issues 透出（保存失败可逐字段/逐节点回显）", async () => {
    const thrown = await probe(async () =>
      envelope(
        {
          code: 42201,
          message: "节点分派保存校验未通过（2 项）",
          data: [
            { field: "task-review", message: "节点 task-review 步骤 0 config 缺必填" },
            {
              field: "task-apply",
              message: "节点 task-apply 兜底链非法（REGION/SUPERIOR/DISPATCH_CENTER 封闭集）：MOON",
            },
          ],
          traceId: "t",
        },
        422,
      ),
    )
      .GET("/probe")
      .catch((error: unknown) => error);
    expect(thrown).toBeInstanceOf(ApiError);
    expect((thrown as ApiError).issues).toEqual([
      { field: "task-review", message: "节点 task-review 步骤 0 config 缺必填" },
      {
        field: "task-apply",
        message: "节点 task-apply 兜底链非法（REGION/SUPERIOR/DISPATCH_CENTER 封闭集）：MOON",
      },
    ]);
  });

  it("非明细形态的 data 不误吞为 issues（null / 对象 / 畸形项一律空集）", async () => {
    for (const data of [null, { any: "object" }, [{ field: "a" }, { message: "b" }, "raw"]]) {
      const thrown = await probe(async () =>
        envelope({ code: 42201, message: "校验失败", data, traceId: "t" }, 422),
      )
        .GET("/probe")
        .catch((error: unknown) => error);
      expect((thrown as ApiError).issues).toEqual([]);
    }
  });
});

describe("X-Actor-Id 集中注入", () => {
  /** 捕获请求头探针：fetchImpl 记下 openapi-fetch 构造的 Request 头（onRequest 改头后） */
  function headerProbe(): {
    client: { GET(url: string, init?: unknown): Promise<unknown> };
    seen: () => Headers | undefined;
  } {
    let captured: Headers | undefined;
    const client = createKortexClient("http://local.test", async (input) => {
      captured = input instanceof Request ? input.headers : new Headers();
      return envelope({ code: 0, message: "OK", data: null, traceId: "t" });
    }) as unknown as { GET(url: string, init?: unknown): Promise<unknown> };
    return { client, seen: () => captured };
  }

  it("供给器缺位 = 不加头（匿名档，行为与历史一致）", async () => {
    const { client, seen } = headerProbe();
    setActorIdProvider(undefined);
    await client.GET("/probe");
    expect(seen()?.get("X-Actor-Id")).toBeNull();
  });

  it("供给器就位 = 全部请求携带 X-Actor-Id（每次实时求值，切身份即生效）", async () => {
    const { client, seen } = headerProbe();
    let id = "wang-wei";
    setActorIdProvider(() => id);
    await client.GET("/probe");
    expect(seen()?.get("X-Actor-Id")).toBe("wang-wei");
    id = "sys:alarm-gateway";
    await client.GET("/probe");
    expect(seen()?.get("X-Actor-Id")).toBe("sys:alarm-gateway");
  });

  it("供给器空串/空白 = 不加头；显式 per-request 头优先不覆写", async () => {
    const { client, seen } = headerProbe();
    setActorIdProvider(() => "  ");
    await client.GET("/probe");
    expect(seen()?.get("X-Actor-Id")).toBeNull();
    setActorIdProvider(() => "wang-wei");
    await client.GET("/probe", { params: { header: { "X-Actor-Id": "explicit" } } });
    expect(seen()?.get("X-Actor-Id")).toBe("explicit");
  });
});
