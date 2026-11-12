import { render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { afterEach, describe, expect, it } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { TablesModelingPage } from "./index";

// stubFetch 信封形态桩（{code:0,data} 应答——openapi-fetch onResponse 中间件才解得开；
// 表单设计器核心设计 §2-6 口径：组件测试只桩 fetch 层）。

const tableEntry = (name: string) => ({
  tableName: name,
  displayName: name === "kx_work_order" ? "工单主表" : "告警扩展记录",
  status: name === "wo_alarm_record" ? "ACTIVE" : "ACTIVE",
  role: "MAIN",
  platform: name === "kx_work_order",
  currentStructureVersion: name === "kx_work_order" ? 0 : 0,
  ownerFormKey: null,
  driftStatus: "NOT_CHECKED",
  pendingPlanNo: null,
});

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

let stub: ReturnType<typeof stubFetch>;

async function renderPage(): Promise<void> {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(
    <QueryClientProvider client={client}>
      <TablesModelingPage />
    </QueryClientProvider>,
  );
}

describe("数据表建模器页面", () => {
  afterEach(() => {
    stub.restore();
  });

  it("表清单页签加载注册中心数据并渲染平台资产行", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({
        items: [tableEntry("kx_work_order"), tableEntry("wo_alarm_record")],
        page: 1,
        size: 200,
        total: 2,
        totalPages: 1,
      }),
    );
    await renderPage();
    await waitFor(() => {
      expect(screen.getByText("kx_work_order")).toBeTruthy();
      expect(screen.getByText("wo_alarm_record")).toBeTruthy();
    });
    expect(screen.getByText("表清单")).toBeTruthy();
    expect(screen.getByText("建模画布")).toBeTruthy();
    expect(screen.getByText("方案与审核")).toBeTruthy();
    expect(screen.getByText("DDL 台账")).toBeTruthy();
  });

  it("四页签切换到方案面并加载方案列表", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({
        items: [tableEntry("wo_alarm_record")],
        page: 1,
        size: 200,
        total: 1,
        totalPages: 1,
      }),
    );
    stub.on("GET", /\/api\/schema-plans/, () =>
      envelope({
        items: [
          {
            planId: 118,
            planNo: "SP-2026-0118",
            tableName: "wo_alarm_record",
            status: "PENDING_REVIEW",
            targetVersion: 1,
            checksum: "3f9c00000000000000000000000000000000000000000000000000000000d21e",
            changeCount: 2,
            approvedBy: null,
            approvedAt: null,
            rejectReason: null,
            createdBy: "tester",
            createTime: "2026-11-12T01:14:03Z",
            version: 0,
          },
        ],
        page: 1,
        size: 200,
        total: 1,
        totalPages: 1,
      }),
    );
    await renderPage();
    const plansTab = screen.getByRole("tab", { name: "方案与审核" });
    plansTab.click();
    await waitFor(() => {
      expect(screen.getByText("SP-2026-0118")).toBeTruthy();
      expect(screen.getByText("待审核")).toBeTruthy();
    });
  });

  it("DDL 台账页签渲染只读流水", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({ items: [], page: 1, size: 200, total: 0, totalPages: 0 }),
    );
    stub.on("GET", /\/api\/ddl-change-logs/, () =>
      envelope({
        items: [
          {
            logId: 1,
            planNo: "SP-2026-0101",
            tableName: "wo_alarm_record",
            operation: "CREATE_TABLE",
            ddlText: 'CREATE TABLE "wo_alarm_record" (...)',
            checksum: null,
            operator: "tester",
            approvedBy: null,
            result: "SUCCESS",
            durationMs: 356,
            createTime: "2026-11-05T02:18:09Z",
          },
        ],
        page: 1,
        size: 200,
        total: 1,
        totalPages: 1,
      }),
    );
    await renderPage();
    screen.getByRole("tab", { name: "DDL 台账" }).click();
    await waitFor(() => {
      expect(screen.getByText("CREATE_TABLE")).toBeTruthy();
      expect(screen.getByText("SUCCESS")).toBeTruthy();
    });
  });
});
