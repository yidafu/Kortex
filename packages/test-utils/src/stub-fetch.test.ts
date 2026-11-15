import { afterEach, describe, expect, it } from "vitest";
import { stubFetch, type StubFetchHandle } from "./stub-fetch";

/** 请求桩自身回归：它被 9 个页面测试复用，行为漂移会连锁制造假绿。 */
describe("stubFetch", () => {
  let stub: StubFetchHandle | undefined;

  afterEach(() => {
    stub?.restore();
    stub = undefined;
  });

  it("按 method + path 精确匹配，返回信封并记录调用", async () => {
    stub = stubFetch();
    stub.on("GET", "/api/items", () => ({ body: { code: 0, data: [1, 2] } }));

    const response = await fetch("/api/items");
    expect(response.status).toBe(200);
    expect(response.headers.get("content-type")).toContain("application/json");
    expect(await response.json()).toEqual({ code: 0, data: [1, 2] });
    expect(stub.calls).toHaveLength(1);
    expect(stub.calls[0]).toMatchObject({ method: "GET", url: "/api/items", headers: {} });
  });

  it("记录请求方法、URL、JSON body 与请求头（幂等键 / 身份头可断言）", async () => {
    stub = stubFetch();
    stub.on("POST", "/api/orders", () => ({ status: 201, body: { code: 0 } }));

    const response = await fetch("/api/orders", {
      method: "POST",
      headers: { "Idempotency-Key": "k-1", "X-Actor-Id": "alice" },
      body: JSON.stringify({ amount: 3 }),
    });
    expect(response.status).toBe(201);
    expect(stub.calls[0]).toMatchObject({
      method: "POST",
      url: "/api/orders",
      body: { amount: 3 },
      headers: { "idempotency-key": "k-1", "x-actor-id": "alice" },
    });
  });

  it("openapi-fetch 的 Request 对象入口同样读出 body 与 headers", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/forms\/f1$/, () => ({ body: { code: 0 } }));

    const request = new Request("https://example.test/api/forms/f1", {
      method: "PUT",
      headers: { "Idempotency-Key": "publish-1", "X-Actor-Id": "SYSTEM" },
      body: JSON.stringify({ status: "PUBLISHED" }),
    });
    await fetch(request);

    expect(stub.calls).toHaveLength(1);
    expect(stub.calls[0]).toMatchObject({
      method: "PUT",
      body: { status: "PUBLISHED" },
      headers: { "idempotency-key": "publish-1", "x-actor-id": "SYSTEM" },
    });
  });

  it("前缀 * 与 RegExp 路由均生效，且首个命中优先", async () => {
    stub = stubFetch();
    stub.on("GET", "/api/forms*", () => ({ body: { from: "prefix" } }));
    stub.on("GET", /\/api\/tables$/, () => ({ body: { from: "regexp" } }));

    expect(await (await fetch("/api/forms/f1")).json()).toEqual({ from: "prefix" });
    expect(await (await fetch("/api/tables")).json()).toEqual({ from: "regexp" });
    expect(stub.calls).toHaveLength(2);
  });

  it("未登记请求抛错（不外发、不静默）", async () => {
    stub = stubFetch();
    stub.on("GET", "/api/known", () => ({ body: null }));

    await expect(fetch("/api/unknown")).rejects.toThrow(/未登记的请求 GET \/api\/unknown/);
  });

  it("支持自定义响应头与状态码", async () => {
    stub = stubFetch();
    stub.on("GET", "/api/health", () => ({
      status: 503,
      body: { status: "DOWN" },
      headers: { "x-kortex-probe": "db" },
    }));

    const response = await fetch("/api/health");
    expect(response.status).toBe(503);
    expect(response.headers.get("x-kortex-probe")).toBe("db");
    expect(await response.json()).toEqual({ status: "DOWN" });
  });

  it("restore 恢复真实 fetch", () => {
    const original = globalThis.fetch;
    stub = stubFetch();
    expect(globalThis.fetch).not.toBe(original);
    stub.restore();
    stub = undefined;
    expect(globalThis.fetch).toBe(original);
  });
});
