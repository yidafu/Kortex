// 七步工作台组件测试（R15 §11.2/§11.3——stubFetch 只桩 fetch 层）。
// 覆盖：readiness 硬锁推导（步条锁定 + current 自动定位）/ 步②保存载荷形态 + 40902 CAS 横幅 /
// 步⑤矩阵三态循环 + PUT node-bindings 载荷 + 40980 CAS 横幅 / 「按节点预览」跳独立页路由（§11.5 拆页）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../test/render-with-router";
import { FlowFormWorkbench } from "./index";
import type { ReadinessStep } from "../session";

// ---- 桩件 ----

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});
const conflict = (code: number) => ({
  status: 409,
  body: { code, message: "conflict", traceId: "t" },
});

const readiness = (...flags: boolean[]): ReadinessStep[] =>
  flags.map((ready, index) => ({
    step: String(index + 1),
    ready,
    reason: ready ? "" : `步骤${index + 1}未就绪`,
  }));

const detail = (readinessFlags: boolean[]) => ({
  summary: {
    formKey: "device-change",
    name: "设备异动申请",
    woTypeCode: "010204",
    processDefKey: "device-apply-flow",
    status: "DRAFT",
    latestReleaseVersion: null,
    updatedAt: "2026-11-14T10:00:00Z",
  },
  tableGroup: {
    tables: [
      {
        tableName: "kx_work_order",
        role: "MAIN",
        parentTableName: null,
        joinColumn: null,
        displayName: "工单主表",
        sortNo: 0,
        structureVersion: 2,
        status: "ACTIVE",
        ownerFormKey: null,
      },
    ],
  },
  blocks: [
    { blockKey: "basic", title: "基本信息", sortNo: 0 },
    { blockKey: "detail", title: "明细", sortNo: 1 },
  ],
  processDraft: "<bpmn/>",
  processDraftVersionNo: 3,
  nodeBindings: [
    { nodeKey: "start", nodeName: "开始", nodeType: "startEvent", blocks: [] },
    { nodeKey: "task-apply", nodeName: "填写申请", nodeType: "userTask", blocks: [] },
    { nodeKey: "task-review", nodeName: "审核", nodeType: "userTask", blocks: [] },
  ],
  nodeDispatchers: [],
  readiness: readiness(...readinessFlags),
});

const tableEntries = {
  items: [
    {
      tableName: "kx_work_order",
      displayName: "工单主表",
      status: "ACTIVE",
      role: "MAIN",
      platform: true,
      currentStructureVersion: 2,
      ownerFormKey: null,
      driftStatus: "NOT_CHECKED",
      pendingPlanNo: null,
    },
    {
      tableName: "wo_alarm_record",
      displayName: "告警扩展记录",
      status: "ACTIVE",
      role: "MAIN",
      platform: false,
      currentStructureVersion: 1,
      ownerFormKey: null,
      driftStatus: "NOT_CHECKED",
      pendingPlanNo: null,
    },
  ],
  page: 1,
  size: 200,
  total: 2,
  totalPages: 1,
};

const tableDef = (tableName: string) => ({
  tableName,
  displayName: tableName,
  status: "ACTIVE",
  role: "MAIN",
  platform: false,
  currentStructureVersion: 1,
  ownerFormKey: null,
  driftStatus: "NOT_CHECKED",
  columns: [
    { columnName: "business_key", columnType: "varchar", nullable: false },
    { columnName: "alarm_no", columnType: "varchar", nullable: true },
  ],
  indexes: [],
  version: 0,
});

let stub: ReturnType<typeof stubFetch>;

function mountWorkbench(flags: boolean[]) {
  stub.on("GET", /\/api\/flow-forms\/device-change\/table-group$/, () => envelope({ tables: [] }));
  stub.on("GET", /\/api\/flow-forms\/device-change$/, () => envelope(detail(flags)));
  stub.on("GET", /\/api\/tables\/wo_alarm_record$/, () => envelope(tableDef("wo_alarm_record")));
  stub.on("GET", /\/api\/tables/, () => envelope(tableEntries));
  stub.on("GET", /\/api\/forms\/device-change\/fields$/, () => envelope([]));
  return renderWithRouter({
    initialPath: "/design/flow-forms/device-change",
    mounts: {
      "/design/flow-forms/$formKey": <FlowFormWorkbench formKey="device-change" />,
      "/design/flow-forms/$formKey/preview": <div>PREVIEW_PAGE_STUB</div>,
    },
  });
}

describe("流程表单七步工作台", () => {
  afterEach(() => {
    stub.restore();
  });

  it("readiness 硬锁：未就绪后续步渲染 locked（disabled），current 自动定位首个未就绪步", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, true, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("流程表单 · 第 3 步")).toBeTruthy();
    });
    const step7 = screen.getByText("校验与发布").closest("button") as HTMLButtonElement;
    expect(step7.disabled).toBe(true);
    const step2 = screen.getByText("表组与关系").closest("button") as HTMLButtonElement;
    expect(step2.disabled).toBe(false);
    // 已就绪步可回看（步① done 态渲染且可点击）
    const step1 = screen.getByText("表结构").closest("button") as HTMLButtonElement;
    expect(step1.disabled).toBe(false);
  });

  it("步②保存表组：PUT 载荷（主表 + 子表 join + versionNo）形态断言，成功回显 toast", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, false, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("wo_alarm_record")).toBeTruthy();
    });
    // 添加子表：可选表行点「添加子表」→ 对话框选 join 列（默认 business_key）→ 创建
    fireEvent.click(screen.getByRole("button", { name: "添加子表" }));
    await waitFor(() => {
      expect(screen.getByLabelText("选择 join 列（与父表 business_key 相容）")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      expect(screen.getAllByText("子表").length).toBeGreaterThan(0);
    });
    let saved = false;
    stub.on("PUT", /\/api\/flow-forms\/device-change\/table-group$/, () => {
      saved = true;
      return envelope({
        tables: [
          {
            tableName: "kx_work_order",
            role: "MAIN",
            parentTableName: null,
            joinColumn: null,
            displayName: "工单主表",
            sortNo: 0,
            structureVersion: 2,
            status: "ACTIVE",
            ownerFormKey: null,
          },
          {
            tableName: "wo_alarm_record",
            role: "SUB",
            parentTableName: "kx_work_order",
            joinColumn: "business_key",
            displayName: null,
            sortNo: 1,
            structureVersion: 1,
            status: "ACTIVE",
            ownerFormKey: null,
          },
        ],
      });
    });
    fireEvent.click(screen.getByRole("button", { name: "保存表组" }));
    await waitFor(() => {
      expect(saved).toBe(true);
    });
    // openapi-fetch 0.17 经 Request 对象调 fetch——载荷断言走 stub.calls 记录（C8 实证口径）
    const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/table-group"));
    expect(put?.body).toMatchObject({
      versionNo: 0,
      tables: [
        { tableName: "kx_work_order", role: "MAIN", parentTableName: null, joinColumn: null },
        {
          tableName: "wo_alarm_record",
          role: "SUB",
          parentTableName: "kx_work_order",
          joinColumn: "business_key",
        },
      ],
    });
  });

  it("步②CAS 失配 40902 → 冲突横幅 + 刷新入口", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, false, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("保存表组")).toBeTruthy();
    });
    stub.on("PUT", /\/api\/flow-forms\/device-change\/table-group$/, () => conflict(40902));
    fireEvent.click(screen.getByRole("button", { name: "保存表组" }));
    await waitFor(() => {
      expect(screen.getByText("表组草稿已被他处修改，请刷新重试（40902）")).toBeTruthy();
    });
    expect(screen.getByText("刷新")).toBeTruthy();
  });

  it("步⑤矩阵：单元格三态循环 + PUT node-bindings 全量载荷 + 40980 CAS 横幅", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, true, true, true, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("基本信息")).toBeTruthy();
    });
    const cell = screen.getByRole("button", { name: "基本信息 × 填写申请 绑定模式" });
    // — → 展示
    fireEvent.click(cell);
    expect(screen.getByRole("button", { name: "基本信息 × 填写申请 绑定模式" }).textContent).toBe(
      "展示",
    );
    let saved = false;
    let putCount = 0;
    stub.on("PUT", /\/api\/flow-forms\/device-change\/node-bindings$/, () => {
      putCount += 1;
      if (putCount === 1) {
        saved = true;
        return envelope([
          {
            nodeKey: "task-apply",
            nodeName: "填写申请",
            nodeType: "userTask",
            blocks: [{ blockKey: "basic", mode: "VIEW" }],
          },
          { nodeKey: "task-review", nodeName: "审核", nodeType: "userTask", blocks: [] },
        ]);
      }
      // 第二次保存遇 40980 → 冲突横幅（stub 路由先登记者先命中——单处理器按次序分支）
      return conflict(40980);
    });
    fireEvent.click(screen.getByRole("button", { name: "保存绑定" }));
    await waitFor(() => {
      expect(saved).toBe(true);
    });
    const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/node-bindings"));
    expect(put?.body).toMatchObject({
      versionNo: 3,
      bindings: [
        {
          nodeKey: "task-apply",
          nodeType: "userTask",
          blocks: [{ blockKey: "basic", mode: "VIEW" }],
        },
        { nodeKey: "task-review", nodeType: "userTask", blocks: [] },
      ],
    });
    // 第二次保存 → 40980 冲突横幅
    fireEvent.click(screen.getByRole("button", { name: "保存绑定" }));
    await waitFor(() => {
      expect(screen.getByText("草稿已被他处修改，刷新重试（40980）")).toBeTruthy();
    });
  });

  it("「按节点预览」按钮 → navigate 独立预览页路由（§11.5 侧板拆页）", async () => {
    await initLocale();
    stub = stubFetch();
    const { router } = mountWorkbench([true, false, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("保存表组")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "按节点预览" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/flow-forms/device-change/preview");
    });
    expect(screen.getByText("PREVIEW_PAGE_STUB")).toBeTruthy();
  });
});
