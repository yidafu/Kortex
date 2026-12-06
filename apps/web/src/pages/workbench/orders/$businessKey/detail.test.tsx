// 工单详情壳 + 页签组件测试（路由布局方案 M3——PageHeader（返回/标题/业务号 badge/六态 Tag/
// 操作钮行为不变 + 再发一单）/ RouteTabs 页签化切换 / rail SLA 时钟摘要 + 人员时间线 /
// 概览 order 段 / form 页签（formData 键值 + renderPackage HISTORY 渲染 + 回落三读）/
// flow 页签（实例摘要 + 活动简表）/ approvals 页签（状态轨迹 + 闸位表）/ versions 页签 /
// 404 错误态；detail-model 纯函数保留。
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
import { OrderFormTab } from "./form-tab";
import { OrderFlowTab } from "./flow-tab";
import { OrderApprovalsTab } from "./approvals-tab";
import { OrderVersionsTab } from "./versions-tab";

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

/** 回落快照三读端点桩（结构段未下发支路 + 页签直挂共用） */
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

function mountShell(detail: FormDataDetail, extraMounts?: Record<string, React.ReactNode>) {
  const stub = trackedStub();
  stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () => envelope(detail));
  stubSnapshotReads(stub);
  return {
    stub,
    ...renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1",
      mounts: {
        "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage />,
        "/workbench/orders/new/$formKey": <div>FILL_STUB</div>,
        ...extraMounts,
      },
    }),
  };
}

beforeEach(async () => {
  await initLocale();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe("工单详情壳（页签化）", () => {
  it("概览：PageHeader（返回 / 标题 / 业务号 badge / 六态 Tag / 三键禁用 + 再发一单）+ RouteTabs + order 段 + rail", async () => {
    mountShell(detailFixture());
    expect(await screen.findByRole("heading", { level: 1 })).toBeTruthy();
    expect(screen.getAllByText("管网告警处置").length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText("WO-2026-1").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("处理中")).toBeTruthy();
    // 页签行（概览 = 当前路径）
    expect(screen.getByRole("tab", { name: "概览" }).getAttribute("aria-selected")).toBe("true");
    for (const tab of ["表单数据", "流程轨迹", "审批与闸", "数据版本"]) {
      expect(screen.getByRole("tab", { name: tab })).toBeTruthy();
    }
    // order 段（概览主区）
    expect(screen.getByText("60100 / 60110")).toBeTruthy();
    expect(screen.getByText("运维一部")).toBeTruthy();
    expect(screen.getByText("高")).toBeTruthy();
    expect(screen.getByText("IoT 告警 · scada-1")).toBeTruthy();
    expect(screen.getByText("v3")).toBeTruthy();
    // rail：SLA 时钟 + 人员 + 时间线
    expect(screen.getByText("无时限")).toBeTruthy();
    expect(screen.getByText("2026-11-15 08:30")).toBeTruthy();
    expect(screen.getAllByText("张三").length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText("u9").length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText("2026-11-14 08:30")).toBeTruthy();
    expect(screen.getByText("2026-11-14 09:00")).toBeTruthy();
    // 操作钮行为：operations.update = true → 更新可用（更新弹框入口）；延期两键恒 placeholder
    const holders = screen.getAllByTitle("操作随批次启用");
    expect(holders).toHaveLength(2);
    expect((screen.getByRole("button", { name: "更新" }) as HTMLButtonElement).disabled).toBe(
      false,
    );
    for (const name of ["申请延期", "延期审批"]) {
      expect((screen.getByRole("button", { name }) as HTMLButtonElement).disabled).toBe(true);
    }
    expect(screen.queryByText(/extensionApply/)).toBeNull();
    // 返回工单列表
    expect(screen.getByRole("button", { name: "返回工单列表" })).toBeTruthy();
  });

  it("deadlineMark 四态（rail SLA 时钟摘要）", async () => {
    mountShell(
      detailFixture({
        deadline: { deadlineAt: "2026-11-15T08:30:00Z", sla: { conclusion: "OVERDUE" } },
      }),
    );
    expect(await screen.findByText("已超期")).toBeTruthy();
    cleanup();
    mountShell(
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
    mountShell(detailFixture({ deadline: { sla: { conclusion: "ON_TIME", escalated: true } } }));
    expect(await screen.findByText("已催办")).toBeTruthy();
    cleanup();
    mountShell(detailFixture({ deadline: undefined }));
    expect(await screen.findByText("未设时限")).toBeTruthy();
    cleanup();
  });

  it("页签切换 → 子路由 URL（/form）+ 页签组件渲染", async () => {
    const { router } = mountShell(detailFixture(), {
      "/workbench/orders/$businessKey/form": <OrderFormTab businessKey="WO-2026-1" />,
    });
    await waitFor(() => expect(screen.getByRole("tab", { name: "表单数据" })).toBeTruthy());
    fireEvent.click(screen.getByRole("tab", { name: "表单数据" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/WO-2026-1/form");
    });
    // 页签组件接管主区（formData 键值表可见——概览 order 段字段退场）
    await waitFor(() => expect(screen.getByText("业务数据")).toBeTruthy());
    expect(screen.getByText("树值A")).toBeTruthy();
  });

  it("再发一单 → /workbench/orders/new/$formKey（携 typeCode 上下文）", async () => {
    const { router } = mountShell(detailFixture());
    fireEvent.click(await screen.findByRole("button", { name: "再发一单" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/orders/new/w1");
    });
    expect(router.state.location.search).toMatchObject({ typeCode: "60100" });
    expect(screen.getByText("FILL_STUB")).toBeTruthy();
  });

  it("404 → notFound 空态 + 返回工单列表；其他错误 → loadFailed + 重试", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () => errorBody(40490, "单据不存在", 404));
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1",
      mounts: { "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage /> },
    });
    expect(await screen.findByText("单据不存在或不可见：WO-2026-1")).toBeTruthy();
    // PageHeader 返回钮 + Empty action 同名 → getAll
    expect(screen.getAllByRole("button", { name: "返回工单列表" }).length).toBeGreaterThanOrEqual(
      1,
    );

    const stub2 = trackedStub();
    stub2.on("GET", /\/api\/form-data\/WO-2026-1$/, () => errorBody(50001, "内部错误", 500));
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1",
      mounts: { "/workbench/orders/$businessKey": <WorkbenchOrderDetailPage /> },
    });
    expect(await screen.findByText("详情加载失败：内部错误（50001）")).toBeTruthy();
    expect(screen.getByRole("button", { name: "重试" })).toBeTruthy();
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

describe("详情页签组件（子路由直挂）", () => {
  function mountTab(node: React.ReactNode, extra?: (stub: ReturnType<typeof stubFetch>) => void) {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () => envelope(detailFixture()));
    stubSnapshotReads(stub);
    extra?.(stub);
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1/form",
      mounts: { "/workbench/orders/$businessKey/form": node },
    });
    return stub;
  }

  it("form 页签：formData 键值（跳空值 / 复合折叠）+ renderPackage HISTORY 只读挂载", async () => {
    mountTab(<OrderFormTab businessKey="WO-2026-1" />);
    expect(await screen.findByText("业务数据")).toBeTruthy();
    // 键值表数据随详情查询异步就绪——主断言走 findBy
    expect(await screen.findByText("树值A")).toBeTruthy();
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
  });

  it("form 页签：结构段未下发 → 回落快照三读装配（HISTORY 只读 + 数据取 formData 树）", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () =>
      envelope(detailFixture({ renderPackage: null })),
    );
    stubSnapshotReads(stub);
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1/form",
      mounts: { "/workbench/orders/$businessKey/form": <OrderFormTab businessKey="WO-2026-1" /> },
    });
    await waitFor(() => {
      expect((screen.getByLabelText("告警标题字段") as HTMLInputElement).value).toBe("树值A");
    });
    expect(screen.queryByRole("button", { name: "提交" })).toBeNull();
  });

  it("flow 页签：实例摘要 + 活动（节点/状态/办理人）简表；null → 空态卡", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () =>
      envelope(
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
      ),
    );
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1/flow",
      mounts: { "/workbench/orders/$businessKey/flow": <OrderFlowTab businessKey="WO-2026-1" /> },
    });
    expect(await screen.findByText("流程进度")).toBeTruthy();
    // 行数据随详情查询异步就绪——数据断言走 findBy
    expect(await screen.findByText("RUNNING · 标准审批")).toBeTruthy();
    expect(screen.getByRole("columnheader", { name: "节点" })).toBeTruthy();
    expect(screen.getByRole("columnheader", { name: "办理人" })).toBeTruthy();
    expect(screen.getByText("审批")).toBeTruthy();
    expect(screen.getByText("派单")).toBeTruthy();
    expect(screen.getByText("sys")).toBeTruthy();

    // null → 空态
    cleanup();
    const stub2 = trackedStub();
    stub2.on("GET", /\/api\/form-data\/WO-2026-1$/, () => envelope(detailFixture()));
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1/flow",
      mounts: { "/workbench/orders/$businessKey/flow": <OrderFlowTab businessKey="WO-2026-1" /> },
    });
    expect(await screen.findByText(/流程段暂不可用/)).toBeTruthy();
  });

  it("approvals 页签：状态轨迹表 + 闸位记录表（gate/状态词表中文映射）", async () => {
    mountTab(<OrderApprovalsTab businessKey="WO-2026-1" />, (stub) => {
      stub.on("GET", /\/api\/form-data\/WO-2026-1\/transitions/, () =>
        envelope({
          items: [
            {
              seq: 1,
              action: "DISPATCH",
              fromStatus: "PENDING_DISPATCH",
              toStatus: "PENDING_ACCEPT",
              actor: "sys:dispatch",
              actorName: null,
              occurredAt: "2026-11-14T08:40:00Z",
              eventId: "e1",
            },
          ],
          total: 1,
        }),
      );
      stub.on("GET", /\/api\/form-data\/WO-2026-1\/gates$/, () =>
        envelope([
          {
            gateId: "g1",
            businessKey: "WO-2026-1",
            gate: "PRE",
            defKey: "std-approval",
            approvalInstanceId: "WO-2026-1",
            submitDocVersion: 2,
            status: "APPROVED",
            decidedBy: "u2",
            decidedAt: "2026-11-14T08:20:00Z",
            comment: "同意",
          },
        ]),
      );
    });
    expect(await screen.findByText("状态轨迹")).toBeTruthy();
    expect(await screen.findByText("DISPATCH")).toBeTruthy();
    expect(screen.getByText("待派单")).toBeTruthy();
    expect(screen.getByText("待接单")).toBeTruthy();
    expect(screen.getByText("2026-11-14 08:40")).toBeTruthy();
    expect(screen.getByText("闸位记录")).toBeTruthy();
    expect(screen.getByText("前置审批")).toBeTruthy();
    expect(screen.getByText("std-approval")).toBeTruthy();
    expect(screen.getByText("已通过")).toBeTruthy();
    expect(screen.getByText("同意")).toBeTruthy();
  });

  it("approvals 页签空数据：双表各自空态", async () => {
    mountTab(<OrderApprovalsTab businessKey="WO-2026-1" />, (stub) => {
      stub.on("GET", /\/api\/form-data\/WO-2026-1\/transitions/, () =>
        envelope({ items: [], total: 0 }),
      );
      stub.on("GET", /\/api\/form-data\/WO-2026-1\/gates$/, () => envelope([]));
    });
    expect(await screen.findByText("暂无状态迁移记录")).toBeTruthy();
    expect(screen.getByText("本单无闸位记录")).toBeTruthy();
  });

  it("versions 页签：版本元数据列表（vN / 缘由 / 操作人 / 时间）", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/form-data\/WO-2026-1$/, () => envelope(detailFixture()));
    stub.on("GET", /\/api\/form-data\/WO-2026-1\/versions$/, () =>
      envelope([
        {
          docVersion: 1,
          reason: "创建",
          createdBy: "u1",
          createdAt: "2026-11-14T08:30:00Z",
        },
        {
          docVersion: 3,
          reason: "处理更新",
          createdBy: "u9",
          createdAt: "2026-11-15T09:00:00Z",
        },
      ]),
    );
    renderWithRouter({
      initialPath: "/workbench/orders/WO-2026-1/versions",
      mounts: {
        "/workbench/orders/$businessKey/versions": <OrderVersionsTab businessKey="WO-2026-1" />,
      },
    });
    expect(await screen.findByText("v1")).toBeTruthy();
    expect(screen.getByText("v3")).toBeTruthy();
    expect(screen.getByText("创建")).toBeTruthy();
    expect(screen.getByText("处理更新")).toBeTruthy();
    expect(screen.getByText("2026-11-15 09:00")).toBeTruthy();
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
    // §6 状态色映射权威（PENDING_APPROVAL→violet / PENDING_DISPATCH→warning /
    // PENDING_ACCEPT·PROCESSING→primary / CLOSED·CANCELLED→muted）
    expect(statusToneOf("PENDING_APPROVAL" as WorkOrderStatus)).toBe("violet");
    expect(statusToneOf("PENDING_DISPATCH" as WorkOrderStatus)).toBe("warning");
    expect(statusToneOf("PENDING_ACCEPT" as WorkOrderStatus)).toBe("primary");
    expect(statusToneOf("PROCESSING" as WorkOrderStatus)).toBe("primary");
    expect(statusToneOf("CLOSED" as WorkOrderStatus)).toBe("muted");
    expect(statusToneOf("CANCELLED" as WorkOrderStatus)).toBe("muted");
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
