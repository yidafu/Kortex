// 发起会话 hook 测试（§5-1 WB3 行 hook 级断言：30s 暂存定时器 fake timers〔脏态触发 /
// 清洁态跳过〕、幂等键会话一次生成、草稿反查恢复基线不脏、CAS 40902 重试）。
import { act } from "@testing-library/react";
import { renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { runtimeClient } from "../../runtime-client";
import { AUTO_SAVE_INTERVAL_MS, useLaunchSession } from "./use-launch-session";

/** 请求桩与请求捕获统一在 afterEach 恢复——断言先失败也不会污染后续用例。 */
const activeStubs: Array<ReturnType<typeof stubFetch>> = [];

type CapturedRequest = {
  method: string;
  url: string;
  idemKey: string | null;
  body: unknown;
};

/** 当前捕获目标：openapi-fetch 的 use() 不可注销，只能用可重置引用切换（见 captureRequests）。 */
let activeCapture: { seen: CapturedRequest[] } | null = null;

function trackedStub(): ReturnType<typeof stubFetch> {
  const stub = stubFetch();
  activeStubs.push(stub);
  return stub;
}

afterEach(() => {
  activeCapture = null;
  activeStubs.splice(0).forEach((stub) => stub.restore());
});

const envelope = (data: unknown, status = 200) => ({
  status,
  body: { code: 0, message: "OK", data, traceId: "t" },
});
const errorEnvelope = (code: number, message: string, status: number) => ({
  status,
  body: { code, message, data: null, traceId: "t" },
});

/**
 * 请求捕获（openapi-fetch 经 Request 对象调 fetch——init 为 undefined，stubFetch 记不到
 * body / headers；经 runtimeClient onRequest 中间件从 request.clone() 读）。
 * 中间件不可注销，因此**全程只注册一次**，写入目标由 activeCapture 指定；afterEach 统一清空。
 * 旧实现每个用例都注册一个中间件 + `restore: () => undefined` 空实现，断言先失败时单例
 * client 上的中间件永久累积，会改变后续用例的请求捕获行为。
 */
let captureMiddlewareRegistered = false;

function captureRequests(): {
  seen: CapturedRequest[];
  restore: () => void;
} {
  const seen: CapturedRequest[] = [];
  if (!captureMiddlewareRegistered) {
    runtimeClient.use({
      onRequest({ request }: { request: Request }) {
        const sink = activeCapture?.seen;
        if (!sink) return undefined;
        const entry: CapturedRequest = {
          method: request.method,
          url: request.url,
          idemKey: request.headers.get("Idempotency-Key"),
          body: undefined,
        };
        if (request.method !== "GET" && request.method !== "HEAD") {
          void request
            .clone()
            .text()
            .then((raw) => {
              entry.body = raw === "" ? undefined : JSON.parse(raw);
            })
            .catch(() => undefined);
        }
        sink.push(entry);
        return undefined;
      },
    });
    captureMiddlewareRegistered = true;
  }
  activeCapture = { seen };
  return {
    seen,
    restore: () => {
      if (activeCapture?.seen === seen) activeCapture = null;
    },
  };
}

const FORMS_STUBS = () => {
  const stub = trackedStub();
  stub.on("GET", /\/api\/forms\/w1$/, () =>
    envelope({
      formKey: "w1",
      name: "告警表单",
      status: "PUBLISHED",
      currentVersion: 3,
      versionNo: 0,
    }),
  );
  stub.on("GET", /\/api\/forms\/w1\/fields$/, () =>
    envelope([{ fieldKey: "f1", label: "告警标题", dataType: "string", widget: "input" }]),
  );
  stub.on("GET", /\/api\/forms\/w1\/layout$/, () => envelope({ blocks: [] }));
  stub.on("GET", /\/api\/form-meta$/, () =>
    envelope({ dataTypes: [], widgets: [], validationRuleTypes: [] }),
  );
  return stub;
};

const DRAFT_ROW = {
  draftId: "d1",
  formKey: "w1",
  title: "草稿",
  schemaVersion: 3,
  versionNo: 1,
  updatedAt: "2026-11-14T01:00:00Z",
};

function renderSession(navigate = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const harness = renderHook(
    () =>
      useLaunchSession({
        formKey: "w1",
        typeCode: "60100",
        typeName: "一网统管告警",
        navigate: navigate as (opts: { to: string; params: { businessKey: string } }) => void,
      }),
    {
      wrapper: ({ children }) => (
        <QueryClientProvider client={client}>{children}</QueryClientProvider>
      ),
    },
  );
  return { ...harness, navigate };
}

let dateNow: MockInstance | undefined;

beforeEach(async () => {
  await initLocale();
  localStorage.clear();
  dateNow = vi.spyOn(Date.prototype, "toLocaleTimeString").mockReturnValue("10:00:00");
});

afterEach(() => {
  vi.useRealTimers();
  dateNow?.mockRestore();
});

describe("幂等键绑表单会话", () => {
  it("同会话重渲染键不变；新会话新键（Q-TC03-04）", async () => {
    const stub = FORMS_STUBS();
    stub.on("GET", /\/api\/form-data\/drafts/, () => envelope({ items: [], total: 0 }));
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const first = renderSession();
    await waitFor(() => expect(first.result.current.pkg).not.toBeNull());
    const keyBefore = first.result.current.sessionKey;
    await act(async () => {
      first.result.current.setTitle("标题");
    });
    expect(first.result.current.sessionKey).toBe(keyBefore);
    first.unmount();

    const second = renderSession();
    await waitFor(() => expect(second.result.current.pkg).not.toBeNull());
    expect(second.result.current.sessionKey).not.toBe(keyBefore);
    second.unmount();
  });
});

describe("30s 自动暂存定时器（fake timers）", () => {
  it("脏态触发：停手 30s 落 POST 草稿（载荷 = 最新主表值）；成功后清洁态不再落", async () => {
    const stub = FORMS_STUBS();
    stub.on("GET", /\/api\/form-data\/drafts/, () => envelope({ items: [], total: 0 }));
    stub.on("POST", /\/api\/form-data\/drafts$/, () => envelope(DRAFT_ROW));
    const capture = captureRequests();
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const harness = renderSession();
    await waitFor(() => expect(harness.result.current.pkg).not.toBeNull());
    await act(async () => {
      harness.result.current.notifyValues({ f1: "内容" });
    });
    expect(harness.result.current.dirty).toBe(true);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(AUTO_SAVE_INTERVAL_MS + 1_000);
    });
    const draftPosts = capture.seen.filter(
      (entry) => entry.method === "POST" && entry.url.includes("/api/form-data/drafts"),
    );
    expect(draftPosts).toHaveLength(1);
    await waitFor(() => expect(draftPosts[0]!.body).toBeDefined());
    expect(
      (draftPosts[0]!.body as { formKey: string; payload: { main: Record<string, unknown> } })
        .payload.main,
    ).toEqual({ f1: "内容" });
    // 成功后 localSession 置位 + dirty 归零 → 清洁态跳过（armed false，定时器已清）
    await act(async () => {
      await vi.advanceTimersByTimeAsync(AUTO_SAVE_INTERVAL_MS * 2);
    });
    expect(
      capture.seen.filter(
        (entry) => entry.method === "POST" && entry.url.includes("/api/form-data/drafts"),
      ),
    ).toHaveLength(1);
    expect(
      capture.seen.filter(
        (entry) => entry.method === "PUT" && entry.url.includes("/api/form-data/drafts"),
      ),
    ).toHaveLength(0);
    expect(harness.result.current.dirty).toBe(false);
    expect(harness.result.current.savedAt).not.toBeNull();
    harness.unmount();
    capture.restore();
  });

  it("清洁态跳过：无改动不落盘", async () => {
    const stub = FORMS_STUBS();
    stub.on("GET", /\/api\/form-data\/drafts/, () => envelope({ items: [], total: 0 }));
    let draftPosts = 0;
    stub.on("POST", /\/api\/form-data\/drafts$/, () => {
      draftPosts += 1;
      return envelope(DRAFT_ROW);
    });
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const harness = renderSession();
    await waitFor(() => expect(harness.result.current.pkg).not.toBeNull());
    await act(async () => {
      await vi.advanceTimersByTimeAsync(AUTO_SAVE_INTERVAL_MS * 2.5);
    });
    expect(draftPosts).toBe(0);
    harness.unmount();
  });

  it("CAS 40902（PUT 更新面）：反查服务端最新版本重试一次后成功", async () => {
    const stub = FORMS_STUBS();
    stub.on("GET", /\/api\/form-data\/drafts\?/, () => envelope({ items: [], total: 0 }));
    let conflictSeen = false;
    let reReadSeen = false;
    let putCount = 0;
    stub.on("POST", /\/api\/form-data\/drafts$/, () => envelope({ ...DRAFT_ROW, versionNo: 1 }));
    stub.on("PUT", /\/api\/form-data\/drafts\/d1$/, () => {
      putCount += 1;
      if (!conflictSeen) {
        conflictSeen = true;
        return errorEnvelope(40902, "版本冲突", 409);
      }
      return envelope({ ...DRAFT_ROW, versionNo: 7 });
    });
    stub.on("GET", /\/api\/form-data\/drafts\/d1$/, () => {
      reReadSeen = true;
      return envelope({ ...DRAFT_ROW, versionNo: 6, payload: { main: {} } });
    });
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const harness = renderSession();
    await waitFor(() => expect(harness.result.current.pkg).not.toBeNull());
    // 第一轮：POST 建草稿（v1）
    await act(async () => {
      harness.result.current.notifyValues({ f1: "x" });
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(AUTO_SAVE_INTERVAL_MS + 1_000);
    });
    // 第二轮：PUT CAS 失配 → 反查最新 versionNo → 重试成功
    await act(async () => {
      harness.result.current.notifyValues({ f1: "y" });
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(AUTO_SAVE_INTERVAL_MS + 1_000);
    });
    expect(conflictSeen).toBe(true);
    expect(reReadSeen).toBe(true);
    expect(putCount).toBe(2);
    expect(harness.result.current.savedAt).not.toBeNull();
    harness.unmount();
  });
});

describe("草稿反查恢复（P2-08）", () => {
  it("formKey 单条命中 → 详情回填基线；恢复值判清洁不脏", async () => {
    const stub = FORMS_STUBS();
    stub.on("GET", /\/api\/form-data\/drafts\?/, () => envelope({ items: [DRAFT_ROW], total: 1 }));
    stub.on("GET", /\/api\/form-data\/drafts\/d1$/, () =>
      envelope({ ...DRAFT_ROW, payload: { main: { f1: "草稿值" } } }),
    );
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const harness = renderSession();
    await waitFor(() => expect(harness.result.current.restored).toBe(true));
    expect(harness.result.current.dirty).toBe(false);
    await act(async () => {
      harness.result.current.notifyValues({ f1: "草稿值" });
    });
    expect(harness.result.current.dirty).toBe(false);
    await act(async () => {
      harness.result.current.notifyValues({ f1: "改了" });
    });
    expect(harness.result.current.dirty).toBe(true);
    harness.unmount();
  });

  it("多条命中不自动恢复（restored 恒 false）", async () => {
    const stub = FORMS_STUBS();
    stub.on("GET", /\/api\/form-data\/drafts\?/, () =>
      envelope({ items: [DRAFT_ROW, DRAFT_ROW], total: 2 }),
    );
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const harness = renderSession();
    await waitFor(() => expect(harness.result.current.pkg).not.toBeNull());
    expect(harness.result.current.restored).toBe(false);
    harness.unmount();
  });
});
