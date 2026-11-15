import { describe, expect, it } from "vitest";
import { ApiError, createKortexClient } from "./client";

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
});
