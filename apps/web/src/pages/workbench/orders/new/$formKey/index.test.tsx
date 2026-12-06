// 发起工单第二步填报页集成测试（路由布局方案 M2 迁移——原 launch/$formKey/index.test.tsx
// 平移换挂载：草稿反查恢复填充、提交 422 issues 字段级回显、成功跳转 /workbench/orders/$businessKey
// + chips 写入 + 草稿清理、幂等键失败原键重试同单、标题空守卫）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { runtimeClient } from "../../../runtime-client";
import { renderWithRouter } from "../../../../../test/render-with-router";
import { WorkbenchOrderNewFillPage } from "./index";

/** 请求桩统一在 afterEach 恢复——restore 放 it 末尾断言失败会污染后续用例。 */
const activeStubs: Array<ReturnType<typeof stubFetch>> = [];

function trackedStub(): ReturnType<typeof stubFetch> {
  const stub = stubFetch();
  activeStubs.push(stub);
  return stub;
}

afterEach(() => {
  activeStubs.splice(0).forEach((stub) => stub.restore());
});

const envelope = (data: unknown, status = 200) => ({
  status,
  body: { code: 0, message: "OK", data, traceId: "t" },
});
const errorBody = (code: number, message: string, status: number) => ({
  status,
  body: { code, message, data: null, traceId: "t" },
});

const DRAFT_ROW = {
  draftId: "d1",
  formKey: "w1",
  title: "草稿标题",
  schemaVersion: 3,
  versionNo: 1,
  updatedAt: "2026-11-14T01:00:00Z",
};

/** 页面依赖端点桩（三读 + 草稿族 + 创建）；返回请求捕获（onRequest 中间件读 Request） */
function stubWorkspace(opts?: { drafts?: { items: unknown[]; total: number } }) {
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
    envelope([
      {
        fieldKey: "f1",
        label: "告警标题字段",
        dataType: "string",
        widget: "input",
        required: true,
      },
    ]),
  );
  stub.on("GET", /\/api\/forms\/w1\/layout$/, () => envelope({ blocks: [] }));
  stub.on("GET", /\/api\/form-meta$/, () =>
    envelope({ dataTypes: [], widgets: [], validationRuleTypes: [] }),
  );
  stub.on("GET", /\/api\/form-data\/drafts\?/, () =>
    envelope(opts?.drafts ?? { items: [], total: 0 }),
  );
  stub.on("GET", /\/api\/form-data\/drafts\/d1$/, () =>
    envelope({ ...DRAFT_ROW, payload: { main: { f1: "草稿内容" } } }),
  );
  const seen: { method: string; url: string; idemKey: string | null; body: string }[] = [];
  runtimeClient.use({
    onRequest({ request }: { request: Request }) {
      const entry = {
        method: request.method,
        url: request.url,
        idemKey: request.headers.get("Idempotency-Key"),
        body: "",
      };
      if (request.method !== "GET") {
        void request
          .clone()
          .text()
          .then((raw) => {
            entry.body = raw;
          })
          .catch(() => undefined);
      }
      seen.push(entry);
      return undefined;
    },
  });
  return { stub, seen };
}

function renderFillPage() {
  return renderWithRouter({
    initialPath:
      "/workbench/orders/new/w1?typeCode=60100&typeName=%E4%B8%80%E7%BD%91%E7%BB%9F%E7%AE%A1%E5%91%8A%E8%AD%A6",
    mounts: {
      "/workbench/orders/new/$formKey": <WorkbenchOrderNewFillPage />,
      "/workbench/orders/new": <div>NEW_STUB</div>,
      "/workbench/orders/$businessKey": <div>ORDER_PLACEHOLDER</div>,
    },
  });
}

async function fillAndSubmit(fieldValue: string): Promise<void> {
  fireEvent.change(screen.getByLabelText("工单标题"), { target: { value: "机房巡检异常" } });
  fireEvent.change(screen.getByLabelText("告警标题字段"), { target: { value: fieldValue } });
  fireEvent.click(screen.getByRole("button", { name: "提交工单" }));
}

beforeEach(async () => {
  await initLocale();
  localStorage.clear();
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("发起工单第二步填报", () => {
  it("草稿反查恢复：formKey 单条命中回填主表值（P2-08）", async () => {
    stubWorkspace({ drafts: { items: [DRAFT_ROW], total: 1 } });
    renderFillPage();
    const field = (await screen.findByLabelText("告警标题字段")) as HTMLInputElement;
    await waitFor(() => {
      expect(field.value).toBe("草稿内容");
    });
    expect(screen.getByText("已恢复本地草稿")).toBeTruthy();
  });

  it("提交 422 → issues 字段级回显（SubmitVerdict Reject 形态）", async () => {
    const { stub } = stubWorkspace();
    stub.on("POST", /\/api\/form-data$/, () => ({
      status: 422,
      body: {
        code: 42201,
        message: "校验失败",
        data: [{ field: "f1", message: "字段值非法" }],
        traceId: "t",
      },
    }));
    renderFillPage();
    await waitFor(() => expect(screen.getByLabelText("告警标题字段")).toBeTruthy());
    await fillAndSubmit("任意值");
    await waitFor(() => {
      expect(screen.getByText("字段值非法")).toBeTruthy();
    });
  });

  it("成功链：跳转 /workbench/orders/$businessKey + chips 写入 + 草稿清理（DELETE）", async () => {
    const { stub, seen } = stubWorkspace({ drafts: { items: [DRAFT_ROW], total: 1 } });
    stub.on("POST", /\/api\/form-data$/, () =>
      envelope({ businessKey: "WO-2026-1", docVersion: 1, status: "PENDING_DISPATCH" }),
    );
    stub.on("DELETE", /\/api\/form-data\/drafts\/d1$/, () => ({ status: 204, body: "" }));
    const { router } = renderFillPage();
    await waitFor(() => {
      expect((screen.getByLabelText("告警标题字段") as HTMLInputElement).value).toBe("草稿内容");
    });
    await fillAndSubmit("草稿内容");
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/WO-2026-1");
    });
    expect(screen.getByText("ORDER_PLACEHOLDER")).toBeTruthy();
    await waitFor(() => {
      const recents = JSON.parse(
        localStorage.getItem("kortex.workbench.launch.recent") ?? "[]",
      ) as {
        typeCode: string;
        formKey: string;
      }[];
      expect(recents[0]).toEqual({ typeCode: "60100", name: "一网统管告警", formKey: "w1" });
    });
    await waitFor(() => {
      expect(
        seen.some(
          (entry) => entry.method === "DELETE" && entry.url.includes("/api/form-data/drafts/d1"),
        ),
      ).toBe(true);
    });
  });

  it("提交失败（5xx）保留原幂等键重试同单（Q-TC03-04）", async () => {
    const { stub, seen } = stubWorkspace();
    let createCalls = 0;
    stub.on("POST", /\/api\/form-data$/, () => {
      createCalls += 1;
      if (createCalls === 1) return errorBody(50001, "内部错误", 500);
      return envelope({ businessKey: "WO-2", docVersion: 1, status: "PENDING_DISPATCH" });
    });
    const { router } = renderFillPage();
    await waitFor(() => expect(screen.getByLabelText("告警标题字段")).toBeTruthy());
    await fillAndSubmit("第一次");
    await waitFor(() => expect(createCalls).toBe(1));
    await waitFor(() => {
      expect((screen.getByRole("button", { name: "提交工单" }) as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
    fireEvent.click(screen.getByRole("button", { name: "提交工单" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/WO-2");
    });
    await waitFor(() => {
      const posts = seen.filter(
        (entry) => entry.method === "POST" && entry.url.endsWith("/api/form-data"),
      );
      expect(posts).toHaveLength(2);
      expect(posts[0]!.idemKey).not.toBeNull();
      expect(posts[1]!.idemKey).toBe(posts[0]!.idemKey);
    });
  });

  it("标题空 → beforeSubmit 守卫拦截（不出网）", async () => {
    const { seen } = stubWorkspace();
    renderFillPage();
    await waitFor(() => expect(screen.getByLabelText("告警标题字段")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("告警标题字段"), { target: { value: "x" } });
    fireEvent.click(screen.getByRole("button", { name: "提交工单" }));
    await waitFor(() => {
      expect(
        seen.some((entry) => entry.method === "POST" && entry.url.endsWith("/api/form-data")),
      ).toBe(false);
    });
  });
});
