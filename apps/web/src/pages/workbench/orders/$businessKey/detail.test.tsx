// 工单详情页测试（WB5——§5-1 WB5 行组件测试面：六段呈现 / mark 四态 / operations 只读禁用 /
// 404 空态 / 渲染包回落三读 / data-query 行详情导航双路由挂载；stubFetch 请求桩 + renderWithRouter）。
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { WorkbenchDataQueryPage } from "../../data-query";
import type { FormDataDetail, WorkOrderStatus } from "../../runtime-client";
import { renderWithRouter } from "../../../../test/render-with-router";
import {
  assembleHistoryPackage,
  deadlineMarkOf,
  kvRowsOf,
  statusToneOf,
  treeToData,
} from "./detail-model";
import { WorkbenchOrderDetailPage } from "./index";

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

const FORM_META = { dataTypes: [], widgets: [], validationRuleTypes: [] };

/** 详情聚合六段基线（renderPackage 携结构段——coerce 直消费主链路） */
function detailFixture(overrides?: Partial<FormDataDetail>): FormDataDetail {
  return {
    businessKey: "WO-2026-1",
    formKey: "w1",
    docVersion: 3,
    status: "PROCESSING",
    order: {
      businessKey: "WO-2026-1",
      formKey: "w1",
      woTypeCode: "60100",
      woTypeSubCode: "60110",
      title: "管网告警处置",
      description: "泵站压力异常",
      deptCode: "D1",
      deptName: "运维一部",
      startedBy: "u1",
      startedByName: "张三",
      startedAt: "2026-11-14T08:30:00Z",
      priority: "HIGH",
      docStatus: "PROCESSING",
      docVersion: 3,
      deadlineAt: "2026-11-15T08:30:00Z",
      handlerActor: "u9",
      poolKey: null,
      sourceChannel: "IOT_ALARM",
      sourceSystem: "scada-1",
      processingStartedAt: "2026-11-14T09:00:00Z",
      assignedAt: "2026-11-14T08:40:00Z",
      versionNo: 7,
    },
    formData: {
      f1: "树值A",
      f2: 42,
      f3: true,
      empty: "",
      skipNull: null,
      tags: ["a", "b"],
      meta: { level: 2 },
    },
    renderPackage: {
      viewMode: "EDIT",
      editablePaths: ["f1"],
      data: { main: { f1: "渲染值A", f2: 42 }, computed: {} },
      form: {
        fields: [
          { key: "f1", label: "告警标题", dataType: "string", widget: "input" },
          { key: "f2", label: "压力值", dataType: "number", widget: "input" },
        ],
      },
      degraded: false,
    },
    deadline: {
      deadlineAt: "2026-11-15T08:30:00Z",
      sla: { conclusion: "ON_TIME", escalated: false },
      degraded: false,
    },
    operations: { update: true, extensionApply: true, extensionDecide: false },
    flow: null,
    slaDegraded: false,
    ...overrides,
  };
}

/** 回落快照三读端点桩（结构段未下发支路 + 双路由导航支路共用） */
function stubSnapshotReads(stub: ReturnType<typeof stubFetch>): void {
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
    envelope([{ fieldKey: "f1", label: "告警标题字段", dataType: "string", widget: "input" }]),
  );
  stub.on("GET", /\/api\/forms\/w1\/layout$/, () => envelope({ blocks: [] }));
  stub.on("GET", /\/api\/form-meta$/, () => envelope(FORM_META));
}

function mountDetail(detail: FormDataDetail): ReturnType<typeof renderWithRouter> {
  const stub = trackedStub();
  stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () => envelope(detail));
  stubSnapshotReads(stub);
  return renderWithRouter({
    initialPath: "/workbench/orders/WO-2026-1",
    mounts: { "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage /> },
  });
}

beforeEach(async () => {
  await initLocale();
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("工单详情页（WB5）", () => {
  it("六段完整呈现：order 字段 / formData 键值 / renderPackage 只读挂载 / deadline / operations 禁用 / flow 空态", async () => {
    mountDetail(detailFixture());
    expect(await screen.findByText("单据信息")).toBeTruthy();
    // order 段（有则显；标题同现于卡头 hint 与字段行——getAll 断言）
    expect(screen.getByText("WO-2026-1")).toBeTruthy();
    expect(screen.getAllByText("管网告警处置").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("处理中")).toBeTruthy();
    expect(screen.getByText("60100 / 60110")).toBeTruthy();
    expect(screen.getByText("运维一部")).toBeTruthy();
    expect(screen.getByText("张三")).toBeTruthy();
    expect(screen.getByText("u9")).toBeTruthy();
    expect(screen.getByText("高")).toBeTruthy();
    expect(screen.getByText("IoT 告警 · scada-1")).toBeTruthy();
    expect(screen.getByText("2026-11-14 08:30")).toBeTruthy();
    expect(screen.getByText("v3")).toBeTruthy();
    // formData 段（跳过空值 + 复合值折叠）
    expect(screen.getByText("树值A")).toBeTruthy();
    expect(screen.getByText("42")).toBeTruthy();
    expect(screen.getByText('["a","b"]')).toBeTruthy();
    expect(screen.getByText('{"level":2}')).toBeTruthy();
    expect(screen.queryByText("empty")).toBeNull();
    expect(screen.queryByText("skipNull")).toBeNull();
    // renderPackage 段：DynamicForm HISTORY 只读挂载（值取渲染段，与 formData 解耦）
    expect(screen.getByText("表单渲染")).toBeTruthy();
    expect((screen.getByLabelText("告警标题") as HTMLInputElement).value).toBe("渲染值A");
    expect((screen.getByLabelText("压力值") as HTMLInputElement).value).toBe("42");
    expect(screen.queryByRole("button", { name: "提交" })).toBeNull();
    // deadline 段：NONE 徽章 + 截止时间
    expect(screen.getByText("工单时限")).toBeTruthy();
    expect(screen.getByText("无时限")).toBeTruthy();
    expect(screen.getByText("2026-11-15 08:30")).toBeTruthy();
    // operations 段：三键置灰 + tooltip（一期纯只读）
    const holders = screen.getAllByTitle("操作随批次启用");
    expect(holders).toHaveLength(3);
    for (const name of ["更新", "申请延期", "延期审批"]) {
      expect((screen.getByRole("button", { name }) as HTMLButtonElement).disabled).toBe(true);
    }
    expect(screen.getByText(/extensionApply/)).toBeTruthy();
    // flow 段：null 空态卡
    expect(screen.getByText(/流程段暂不可用/)).toBeTruthy();
  });

  it("deadlineMark 四态：OVERDUE / EXTENSION_PENDING / URGED / NONE（详情段客户端合成）", async () => {
    // OVERDUE = SLA 结论
    mountDetail(
      detailFixture({
        deadline: { deadlineAt: "2026-11-15T08:30:00Z", sla: { conclusion: "OVERDUE" } },
      }),
    );
    expect(await screen.findByText("已超期")).toBeTruthy();
    cleanup();
    // EXTENSION_PENDING = 在途延期存在性（优先级最高）+ 摘要呈现
    mountDetail(
      detailFixture({
        deadline: {
          deadlineAt: "2026-11-15T08:30:00Z",
          pendingExtension: {
            appliedBy: "u9",
            proposedUntil: "2026-11-20T08:30:00Z",
            reason: "设备到货延期",
          },
        },
      }),
    );
    expect(await screen.findByText("延期审批中")).toBeTruthy();
    expect(screen.getByText("拟延期至 2026-11-20 08:30")).toBeTruthy();
    expect(screen.getByText("事由：设备到货延期")).toBeTruthy();
    cleanup();
    // URGED = SLA 升级标记
    mountDetail(detailFixture({ deadline: { sla: { conclusion: "ON_TIME", escalated: true } } }));
    expect(await screen.findByText("已催办")).toBeTruthy();
    cleanup();
    // NONE = 无 SLA 投影（段整体缺位）
    mountDetail(detailFixture({ deadline: undefined }));
    expect(await screen.findByText("无时限")).toBeTruthy();
    expect(screen.getByText("未设时限")).toBeTruthy();
    cleanup();
  });

  it("flow 段非 null：实例摘要 + 活动（节点/状态/办理人）简表", async () => {
    mountDetail(
      detailFixture({
        flow: {
          hasFlow: true,
          instanceState: "RUNNING",
          defKey: "std-approval",
          defName: "标准审批",
          activities: [
            { nodeName: "审批", state: "ACTIVE", assignee: "u9" },
            { nodeName: "派单", state: "DONE", assignee: "sys" },
          ],
        },
      }),
    );
    expect(await screen.findByText("流程进度")).toBeTruthy();
    expect(screen.getByText("RUNNING · 标准审批")).toBeTruthy();
    expect(screen.getByRole("columnheader", { name: "节点" })).toBeTruthy();
    expect(screen.getByRole("columnheader", { name: "办理人" })).toBeTruthy();
    expect(screen.getByText("审批")).toBeTruthy();
    expect(screen.getByText("派单")).toBeTruthy();
    expect(screen.getByText("sys")).toBeTruthy();
  });

  it("404 → notFound 空态 + 返回发起向导；其他错误 → loadFailed + 重试", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () => errorBody(40490, "单据不存在", 404));
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1",
      mounts: { "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage /> },
    });
    expect(await screen.findByText("单据不存在或不可见：WO-2026-1")).toBeTruthy();
    expect(screen.getByRole("button", { name: "返回发起向导" })).toBeTruthy();

    const stub2 = trackedStub();
    stub2.on("GET", /\/api\/form-data\/WO-2026-1$/, () => errorBody(50001, "内部错误", 500));
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1",
      mounts: { "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage /> },
    });
    expect(await screen.findByText("详情加载失败：内部错误（50001）")).toBeTruthy();
    expect(screen.getByRole("button", { name: "重试" })).toBeTruthy();
  });

  it("renderPackage 结构段未下发 → 回落快照三读装配（HISTORY 只读 + 数据取 formData 树）", async () => {
    mountDetail(detailFixture({ renderPackage: null }));
    await waitFor(() => {
      expect((screen.getByLabelText("告警标题字段") as HTMLInputElement).value).toBe("树值A");
    });
    expect(screen.queryByRole("button", { name: "提交" })).toBeNull();
  });

  it("数据查询页行「详情」导航 → /workbench/orders/$businessKey（双路由挂载）", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({
        items: [
          {
            tableName: "wo_alarm_record",
            displayName: "告警主表",
            status: "ACTIVE",
            role: "MAIN",
            platform: false,
            currentStructureVersion: 2,
            ownerFormKey: "w1",
            driftStatus: "NOT_CHECKED",
            pendingPlanNo: null,
          },
        ],
        page: 1,
        size: 200,
        total: 1,
        totalPages: 1,
      }),
    );
    stub.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () =>
      envelope({
        tableName: "wo_alarm_record",
        tableType: "MAIN",
        columns: [
          {
            columnName: "title",
            fieldKey: "f1",
            label: "标题",
            dataType: "string",
            pgType: "varchar(128)",
            queryable: true,
            sortable: true,
          },
        ],
      }),
    );
    stub.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () =>
      envelope({
        items: [
          {
            rowId: "r1",
            cells: { title: "管网告警" },
            businessKey: "WO-GRID-1",
            rowNo: 1,
            primary: true,
          },
        ],
        total: 1,
        page: 1,
        size: 20,
        totalPages: 1,
      }),
    );
    stubSnapshotReads(stub);
    stub.on("GET", /\/api\/form-data\/WO-GRID-1$/, () =>
      envelope({
        businessKey: "WO-GRID-1",
        formKey: "w1",
        docVersion: 1,
        status: "PENDING_DISPATCH",
        order: {
          businessKey: "WO-GRID-1",
          formKey: "w1",
          docStatus: "PENDING_DISPATCH",
          docVersion: 1,
        },
        operations: { update: false, extensionApply: false, extensionDecide: false },
        flow: null,
      }),
    );
    const { router } = renderWithRouter({
      initialPath: "/workbench/data-query",
      mounts: {
        "/workbench/data-query": <WorkbenchDataQueryPage />,
        "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage />,
      },
    });
    fireEvent.click(await screen.findByText("告警主表"));
    const open = (await screen.findByRole("button", { name: "详情" })) as HTMLButtonElement;
    fireEvent.click(open);
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/WO-GRID-1");
    });
    expect(await screen.findByText("单据信息")).toBeTruthy();
    expect(screen.getAllByText("WO-GRID-1").length).toBeGreaterThanOrEqual(1);
  });
});

describe("detail-model 纯函数", () => {
  it("deadlineMarkOf 四臂（延期 > 超期 > 升级 > 无）", () => {
    expect(deadlineMarkOf(undefined)).toBe("NONE");
    expect(deadlineMarkOf({ pendingExtension: { proposedUntil: "2026-11-20T00:00:00Z" } })).toBe(
      "EXTENSION_PENDING",
    );
    expect(deadlineMarkOf({ sla: { conclusion: "OVERDUE" } })).toBe("OVERDUE");
    expect(deadlineMarkOf({ sla: { escalated: true } })).toBe("URGED");
  });

  it("kvRowsOf：跳过空值 + 复合值折叠；treeToData：数组容器拆子表", () => {
    expect(kvRowsOf(null)).toEqual([]);
    expect(kvRowsOf({ a: "x", b: "", c: null, d: { k: 1 }, e: [1] })).toEqual([
      { key: "a", value: "x", collapsed: false },
      { key: "d", value: '{"k":1}', collapsed: true },
      { key: "e", value: "[1]", collapsed: true },
    ]);
    const data = treeToData({ f1: 1, sub: [{ c: 1 }] });
    expect(data.main).toEqual({ f1: 1 });
    expect(data.subtables).toEqual([{ key: "sub", primaryRowId: null, rows: [{ c: 1 }] }]);
  });

  it("statusToneOf 六态封闭映射 + assembleHistoryPackage 只读包 / 零字段 null", () => {
    expect(statusToneOf("CANCELLED" as WorkOrderStatus)).toBe("danger");
    expect(statusToneOf("PROCESSING" as WorkOrderStatus)).toBe("success");
    const pkg = assembleHistoryPackage({
      formDef: { formKey: "w1", currentVersion: 2 },
      rows: [{ fieldKey: "f1", label: "F1", dataType: "string" }],
      layout: { blocks: [] },
      main: { f1: "v" },
    });
    expect(pkg?.nodeContext.viewMode).toBe("HISTORY");
    expect(pkg?.nodeContext.editableFields).toEqual([]);
    expect(pkg?.formRef.formVersion).toBe(2);
    expect(
      assembleHistoryPackage({
        formDef: { formKey: "w1", currentVersion: 2 },
        rows: [],
        main: {},
      }),
    ).toBeNull();
  });
});
