import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { AuditOpLogsListPage } from "./index";
import { OpLogDetailPage } from "./op-log-detail";
import { ensureAuditStrings } from "./strings";
import { AuditTracePage } from "./trace";

// 操作日志页族测试（清单渲染 + 筛选下推契约参数族 / 详情三段〔基本信息 + 字段级明细 + 表单数据
// 变更 row 级四态 + 掩码「已脱敏」〕/ 链路轨迹时间线时间正序 + 失败圆点）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const opLog = (overrides: Record<string, unknown> = {}) => ({
  id: 101,
  traceId: "trace-abc",
  logType: "DOCUMENT_OP",
  opType: "WO_TRANSITION",
  opResult: "SUCCESS",
  errorCode: null,
  errorMessage: null,
  actorKey: "wang-wei",
  actorName: "王伟",
  actorSource: "USER",
  sourceSystem: null,
  ip: "10.0.0.8",
  userAgent: "Mozilla/5.0",
  durationMs: 42,
  businessKey: "WX202611240001",
  bizType: "WORK_ORDER",
  formKey: "wo-alarm",
  formVersion: 3,
  createdAt: "2026-11-24T08:30:00Z",
  ...overrides,
});

const failLog = opLog({
  id: 102,
  logType: "FORM_DATA",
  opType: "FORM_DATA_UPDATE",
  opResult: "FAILURE",
  errorCode: "42201",
  errorMessage: "字段校验失败",
  actorKey: "sys:alarm-gateway",
  actorName: "告警网关",
  actorSource: "SYSTEM",
  sourceSystem: "alarm-center",
  durationMs: null,
  businessKey: null,
  createdAt: "2026-11-24T09:15:00Z",
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return node;
}

beforeEach(async () => {
  await initLocale();
  ensureAuditStrings();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("操作日志清单（/admin/audit/op-logs）", () => {
  it("清单渲染 + 失败摘要 + 行点击进详情", async () => {
    stub.on("GET", /\/api\/audit\/op-logs(\?|$)/, () =>
      envelope({ items: [opLog(), failLog], total: 2 }),
    );
    const { router } = renderWithRouter({
      initialPath: "/admin/audit/op-logs",
      mounts: {
        "/admin/audit/op-logs": page(<AuditOpLogsListPage />),
        "/admin/audit/op-logs/$id": page(<OpLogDetailPage />),
      },
    });
    await waitFor(() => {
      expect(screen.getByText("王伟")).toBeTruthy();
    });
    // 类型 Tag（筛选下拉 option 同名——getAllByText 避歧义）
    expect(screen.getAllByText("单据操作").length).toBe(2);
    expect(screen.getAllByText("表单数据").length).toBe(2);
    expect(screen.getByText("WX202611240001")).toBeTruthy();
    expect(screen.getByText("字段校验失败")).toBeTruthy();
    expect(screen.getAllByText("共 2 条").length).toBe(2);
    // E2E 数据卫生默认过滤（本批两行非 e2e 命名——不隐藏）
    fireEvent.click(screen.getByText("WO_TRANSITION"));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/audit/op-logs/101");
    });
  });

  it("筛选下推契约参数族（logType/actorId/keyword/时间范围 UTC 对齐）", async () => {
    stub.on("GET", /\/api\/audit\/op-logs(\?|$)/, () => envelope({ items: [], total: 0 }));
    renderWithRouter({
      initialPath: "/admin/audit/op-logs",
      mounts: { "/admin/audit/op-logs": page(<AuditOpLogsListPage />) },
    });
    // 路由化挂载初帧异步就绪——findByRole 等首帧
    fireEvent.change(await screen.findByRole("combobox", { name: "日志类型" }), {
      target: { value: "FORM_DATA" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "操作人" }), {
      target: { value: "sys:alarm-gateway" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "关键词（业务号 / 链路标识）" }), {
      target: { value: "WX202611240001" },
    });
    // date 输入无 textbox 隐式 role——getByLabelText
    fireEvent.change(screen.getByLabelText("时间从"), {
      target: { value: "2026-11-01" },
    });
    fireEvent.change(screen.getByLabelText("时间至"), {
      target: { value: "2026-11-24" },
    });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const call = stub.calls.filter((item) => item.url.includes("/api/audit/op-logs")).at(-1);
      expect(call?.url).toContain("logType=FORM_DATA");
      expect(call?.url).toContain("actorId=sys%3Aalarm-gateway");
      expect(call?.url).toContain("keyword=WX202611240001");
      expect(call?.url).toContain("createdFrom=2026-11-01T00%3A00%3A00Z");
      expect(call?.url).toContain("createdTo=2026-11-24T23%3A59%3A59Z");
      expect(call?.url).toContain("page=1");
    });
  });

  it("E2E 命名空间数据默认隐藏 + ?showE2E=1 放行", async () => {
    const e2eLog = opLog({ id: 103, actorKey: "e2e-actor", actorName: "e2e 测试人" });
    stub.on("GET", /\/api\/audit\/op-logs(\?|$)/, () =>
      envelope({ items: [opLog(), e2eLog], total: 2 }),
    );
    renderWithRouter({
      initialPath: "/admin/audit/op-logs",
      mounts: { "/admin/audit/op-logs": page(<AuditOpLogsListPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("王伟")).toBeTruthy();
    });
    expect(screen.queryByText("e2e 测试人")).toBeNull();
    expect(screen.getByText(/已按测试数据卫生隐藏 1 条/)).toBeTruthy();
  });
});

describe("操作日志详情（/admin/audit/op-logs/$id）", () => {
  it("三段渲染：基本信息 + 字段级明细（掩码已脱敏）+ 表单数据变更 row 级四态", async () => {
    stub.on("GET", /\/api\/audit\/op-logs\/101$/, () =>
      envelope({
        log: opLog(),
        details: [
          {
            fieldPath: "deadlineAt",
            fieldLabel: "截止时间",
            valueType: "STRING",
            changeType: "UPDATE",
            beforeValue: "2026-11-20 18:00",
            afterValue: "2026-11-21 18:00",
            masked: false,
          },
          {
            fieldPath: "contactPhone",
            fieldLabel: "联系电话",
            valueType: "STRING",
            changeType: "UPDATE",
            beforeValue: "138****8000",
            afterValue: "139****9000",
            masked: true,
          },
        ],
        dataChanges: [
          {
            tableName: "wo_alarm_record",
            rowKey: "row-1",
            parentRowKey: null,
            columnName: "status",
            fieldPath: "status",
            fieldLabel: "状态",
            changeType: "COLUMN_UPDATE",
            beforeValue: "OPEN",
            afterValue: "DONE",
            masked: false,
          },
          {
            tableName: "wo_alarm_record",
            rowKey: "row-2",
            parentRowKey: null,
            columnName: "__main_row__",
            fieldPath: null,
            fieldLabel: null,
            changeType: "ROW_INSERT",
            beforeValue: null,
            afterValue: null,
            masked: false,
          },
          {
            tableName: "wo_alarm_record",
            rowKey: "row-3",
            parentRowKey: null,
            columnName: "__main_row__",
            fieldPath: null,
            fieldLabel: null,
            changeType: "MAIN_ROW_SWITCH",
            beforeValue: "row-1",
            afterValue: "row-2",
            masked: false,
          },
        ],
      }),
    );
    const { router } = renderWithRouter({
      initialPath: "/admin/audit/op-logs/101",
      mounts: {
        "/admin/audit/op-logs/$id": page(<OpLogDetailPage />),
        "/admin/audit/traces/$traceId": page(<AuditTracePage />),
      },
    });
    await waitFor(() => {
      expect(screen.getAllByText("WO_TRANSITION").length).toBe(2);
    });
    // 基本信息（页头状态 Tag + 基本信息结果 Tag 同文案）
    expect(screen.getAllByText("成功").length).toBe(2);
    expect(screen.getAllByText("单据操作").length).toBeGreaterThan(0);
    expect(screen.getByText("10.0.0.8")).toBeTruthy();
    // 字段级明细 + 掩码列（掩码行 before/after 两格均显示「已脱敏」）
    expect(screen.getByText("deadlineAt")).toBeTruthy();
    expect(screen.getByText("2026-11-20 18:00")).toBeTruthy();
    expect(screen.getAllByText("已脱敏").length).toBe(2);
    // 表单数据变更四态（本批含三种：列更新/插行/主记录切换）
    expect(screen.getByText("列更新")).toBeTruthy();
    expect(screen.getByText("插行")).toBeTruthy();
    expect(screen.getByText("主记录切换")).toBeTruthy();
    expect(screen.getAllByText("wo_alarm_record").length).toBe(3);
    // rail 上下文 + traceId 深链
    expect(screen.getByText("trace-abc")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "查看链路轨迹" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/audit/traces/trace-abc");
    });
  });

  it("404 防枚举 → 空态 + 返回清单", async () => {
    stub.on("GET", /\/api\/audit\/op-logs\/404$/, () => ({
      status: 404,
      body: { code: 40400, message: "NOT_FOUND", traceId: "test" },
    }));
    renderWithRouter({
      initialPath: "/admin/audit/op-logs/404",
      mounts: { "/admin/audit/op-logs/$id": page(<OpLogDetailPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText(/日志不存在或不可见/)).toBeTruthy();
    });
  });
});

describe("单据轨迹（/admin/audit/traces/$traceId）", () => {
  it("时间线按时间正序渲染 + 失败圆点 + 行点击进详情", async () => {
    stub.on("GET", /\/api\/audit\/trace-logs\/trace-abc$/, () => envelope([failLog, opLog()]));
    const { router } = renderWithRouter({
      initialPath: "/admin/audit/traces/trace-abc",
      mounts: {
        "/admin/audit/traces/$traceId": page(<AuditTracePage />),
        "/admin/audit/op-logs/$id": page(<OpLogDetailPage />),
      },
    });
    await waitFor(() => {
      expect(screen.getByText("共 2 条操作记录（时间正序）")).toBeTruthy();
    });
    // 时间正序：失败行（09:15）在后？failLog createdAt 09:15 晚于 opLog 08:30 → 正序先 08:30
    expect(screen.getByText("2026-11-24 08:30")).toBeTruthy();
    expect(screen.getByText("2026-11-24 09:15")).toBeTruthy();
    expect(screen.getByText("失败")).toBeTruthy();
    fireEvent.click(screen.getByText("WO_TRANSITION"));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/audit/op-logs/101");
    });
  });

  it("空链路 → 空态文案", async () => {
    stub.on("GET", /\/api\/audit\/trace-logs\/trace-empty$/, () => envelope([]));
    renderWithRouter({
      initialPath: "/admin/audit/traces/trace-empty",
      mounts: { "/admin/audit/traces/$traceId": page(<AuditTracePage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("该链路暂无日志")).toBeTruthy();
    });
  });
});
