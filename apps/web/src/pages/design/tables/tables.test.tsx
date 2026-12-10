import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { TableDdlLogsPage } from "./logs-page";
import { TableModelingPage } from "./modeling-page";
import { TablePlansPage } from "./plans-page";
import { TablesListPage } from "./index";

// 表建模器四页路由化组件测试（stubFetch 只桩 fetch 层）。
// 全部经 renderWithRouter 内存路由挂载——导航断言走 router.state.location；
// openapi-fetch 0.17 经 Request 对象调 fetch——载荷断言走 stub.calls 记录（C8 实证口径）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const tableEntry = (name: string) => ({
  tableName: name,
  displayName: name === "kx_work_order" ? "工单主表" : "告警扩展记录",
  status: "ACTIVE",
  role: "MAIN",
  platform: name === "kx_work_order",
  currentStructureVersion: 0,
  ownerFormKey: null,
  driftStatus: "NOT_CHECKED",
  pendingPlanNo: null,
});

const tableDef = (name: string) => ({
  tableName: name,
  status: "ACTIVE",
  role: "SUB",
  currentStructureVersion: 2,
  driftStatus: "CONSISTENT",
  columns: [
    {
      columnName: "record_id",
      columnType: "bigint",
      length: null,
      precision: null,
      scale: null,
      nullable: false,
      comment: "主键",
    },
    {
      columnName: "business_key",
      columnType: "varchar",
      length: 128,
      precision: null,
      scale: null,
      nullable: false,
      comment: null,
    },
  ],
  indexes: [{ indexName: "idx_alarm_record_bk", unique: false, columns: ["business_key"] }],
  version: 0,
});

const planRow = {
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
};

const planDetail = {
  plan: planRow,
  changes: [
    {
      changeType: "AddColumnChange",
      tableName: "wo_alarm_record",
      column: {
        columnName: "alarm_level",
        columnType: "int",
        length: null,
        precision: null,
        scale: null,
        nullable: true,
        comment: null,
      },
    },
    {
      changeType: "CreateIndexChange",
      tableName: "wo_alarm_record",
      index: { indexName: "idx_alarm_bk", unique: false, columns: ["business_key"] },
    },
  ],
  ddlTexts: ['ALTER TABLE "wo_alarm_record" ADD COLUMN "alarm_level" int NULL;'],
  rollbackSqls: [],
  impact: { referencedBy: [{ formKey: "alarm-form", fieldCount: 3 }], note: null },
};

const logRow = {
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
};

const plansPage = (items: unknown[]) =>
  envelope({ items, page: 1, size: 200, total: items.length, totalPages: 1 });

/** 详情脚手架读（TableDetailScaffold GET /tables/{name}——plans/logs 页签测试共用） */
const stubTableDetail = (): void => {
  stub.on("GET", /\/api\/tables\/wo_alarm_record$/, () => envelope(tableDef("wo_alarm_record")));
};

let stub: ReturnType<typeof stubFetch>;

describe("表清单页（TablesListPage）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("注册中心两行渲染 + 点「结构」导航到该表详情页", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables/, (url) => {
      // 列表查询（/api/tables?...）与详情脚手架读（/api/tables/{name}）共用前缀——按形态分流
      if (url.includes("/api/tables?")) {
        return envelope({
          items: [tableEntry("kx_work_order"), tableEntry("wo_alarm_record")],
          page: 1,
          size: 200,
          total: 2,
          totalPages: 1,
        });
      }
      return envelope(tableDef(url.slice(url.lastIndexOf("/") + 1)));
    });
    const { router } = renderWithRouter({
      initialPath: "/design/tables",
      mounts: {
        "/design/tables": <TablesListPage />,
        "/design/tables/$tableKey": <div data-testid="modeling-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("kx_work_order")).toBeTruthy();
      expect(screen.getByText("wo_alarm_record")).toBeTruthy();
    });
    const row = screen.getByText("wo_alarm_record").closest("tr");
    expect(row).toBeTruthy();
    fireEvent.click(within(row as HTMLElement).getByRole("button", { name: "结构" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/wo_alarm_record");
    });
  });

  it("E2E 命名空间默认隐藏 + 漂移枚举中文映射", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables\?/, () =>
      envelope({
        items: [
          tableEntry("kx_work_order"),
          { ...tableEntry("k2_e2e_main_0000"), driftStatus: "DRIFT_DETECTED" },
        ],
        page: 1,
        size: 200,
        total: 2,
        totalPages: 1,
      }),
    );
    renderWithRouter({
      initialPath: "/design/tables",
      mounts: { "/design/tables": <TablesListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("kx_work_order")).toBeTruthy();
    });
    // k2_e2e_ 前缀默认隐藏
    expect(screen.queryByText("k2_e2e_main_0000")).toBeNull();
    expect(screen.getByText("共 2 张表")).toBeTruthy();
    // 状态筛选下推（查询后请求带 status）
    fireEvent.change(screen.getByLabelText("状态"), { target: { value: "ACTIVE" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const last = stub.calls
        .filter((c) => c.method === "GET" && c.url.includes("/api/tables?"))
        .at(-1);
      expect(last?.url).toContain("status=ACTIVE");
    });
  });

  it("点「新建表」导航到 /design/tables/new", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({ items: [], page: 1, size: 200, total: 0, totalPages: 0 }),
    );
    const { router } = renderWithRouter({
      initialPath: "/design/tables",
      mounts: {
        "/design/tables": <TablesListPage />,
        "/design/tables/new": <div data-testid="create-dest" />,
      },
    });
    await waitFor(() => {
      expect(stub.calls.some((c) => c.url.includes("/api/tables"))).toBe(true);
    });
    fireEvent.click(screen.getByRole("button", { name: "新建表" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/new");
    });
  });

  it("服务端分页：总数自 Page 载体渲染 + 翻页触发带 page=2 的第二次请求", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables/, (url) => {
      const page = Number(new URL(url).searchParams.get("page") ?? "1");
      const items =
        page === 1
          ? [tableEntry("kx_work_order"), tableEntry("wo_alarm_record")]
          : [tableEntry("wo_third_table")];
      // total > pageSize(20) 才有第二页——Page 载体 total 与当页 items 数独立
      return envelope({ items, page, size: 20, total: 21, totalPages: 2 });
    });
    renderWithRouter({
      initialPath: "/design/tables",
      mounts: { "/design/tables": <TablesListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("kx_work_order")).toBeTruthy();
    });
    // total 自响应 Page 载体带出渲染（非 items.length 推导）
    expect(screen.getByText("共 21 条")).toBeTruthy();
    expect(screen.queryByText("wo_third_table")).toBeNull();
    // 翻页 = setState → queryKey 变化 → 真实 refetch（第二次请求带 page=2）
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("wo_third_table")).toBeTruthy();
    });
    const page2Call = stub.calls
      .filter((c) => c.method === "GET" && c.url.includes("/api/tables?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
  });
});

describe("建模画布页（TableModelingPage）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("列定义/索引/拓扑渲染（GET /tables/{name}）", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables\/wo_alarm_record$/, () => envelope(tableDef("wo_alarm_record")));
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record",
      mounts: {
        "/design/tables/$tableKey": <TableModelingPage />,
        "/design/tables/$tableKey/plans": <div data-testid="plans-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("record_id")).toBeTruthy();
    });
    expect(screen.getByText("varchar(128)")).toBeTruthy();
    expect(screen.getByText("bigint")).toBeTruthy();
    expect(screen.getByText(/idx_alarm_record_bk/)).toBeTruthy();
    expect(screen.getByText("本表角色 = SUB")).toBeTruthy();
    expect(screen.getByText(/ORDER 根 = kx_work_order/)).toBeTruthy();
    expect(screen.getByText(/演进白名单/)).toBeTruthy();
  });

  it("生成方案 POST {tableName} + 成功后跳方案与审核页", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables\/wo_alarm_record$/, () => envelope(tableDef("wo_alarm_record")));
    let generated = false;
    stub.on("POST", /\/api\/schema-plans\/generate$/, () => {
      generated = true;
      return envelope({ ...planRow, planId: 119, planNo: "SP-2026-0119" });
    });
    const { router } = renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record",
      mounts: {
        "/design/tables/$tableKey": <TableModelingPage />,
        "/design/tables/$tableKey/plans": <div data-testid="plans-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("record_id")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "生成方案" }));
    await waitFor(() => {
      expect(generated).toBe(true);
    });
    const post = stub.calls.find(
      (c) => c.method === "POST" && c.url.endsWith("/api/schema-plans/generate"),
    );
    expect(post?.body).toEqual({ tableName: "wo_alarm_record" });
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/wo_alarm_record/plans");
    });
  });

  it("表不存在（404 错误信封）→ modelNotFound 呈现", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/tables\/wo_missing$/, () => ({
      status: 404,
      body: { code: 40423, message: "表不存在", traceId: "t" },
    }));
    renderWithRouter({
      initialPath: "/design/tables/wo_missing",
      mounts: {
        "/design/tables/$tableKey": <TableModelingPage />,
        "/design/tables/$tableKey/plans": <div data-testid="plans-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("表不存在或已删除")).toBeTruthy();
    });
  });

  it("详情页签脚手架：统一页头（状态徽标）+ 页签切换改 URL", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    const { router } = renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record",
      mounts: {
        "/design/tables/$tableKey": <TableModelingPage />,
        "/design/tables/$tableKey/plans": <TablePlansPage />,
        "/design/tables/$tableKey/ddl-logs": <TableDdlLogsPage />,
      },
    });
    // 统一页头：状态徽标（已生效）+ 三页签行（结构 = 当前 plain 路由）
    await waitFor(() => {
      expect(screen.getByText("已生效")).toBeTruthy();
    });
    expect(screen.getByRole("tab", { name: "结构" }).getAttribute("aria-selected")).toBe("true");
    // 切页签 → URL 变化（同一资源唯一详情 URL + 子路径页签；页签路由化 = 整页换挂 +
    // 各自页内同款脚手架——plans 页挂载后其页签 active=变更方案，可继续切台账）
    fireEvent.click(screen.getByRole("tab", { name: "变更方案" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/wo_alarm_record/plans");
    });
    await waitFor(() => {
      expect(screen.getByRole("tab", { name: "变更方案" }).getAttribute("aria-selected")).toBe(
        "true",
      );
    });
    fireEvent.click(screen.getByRole("tab", { name: "DDL 台账" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/wo_alarm_record/ddl-logs");
      expect(screen.getByRole("tab", { name: "DDL 台账" }).getAttribute("aria-selected")).toBe(
        "true",
      );
    });
  });
});

describe("方案与审核页（TablePlansPage）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("GET schema-plans 携带 tableName 参数 + 方案列表与审核单详情渲染", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/schema-plans\/118$/, () => envelope(planDetail));
    stub.on("GET", /\/api\/schema-plans/, () => plansPage([planRow]));
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/plans",
      mounts: {
        "/design/tables/$tableKey/plans": <TablePlansPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getAllByText("SP-2026-0118").length).toBeGreaterThan(0);
    });
    const listCall = stub.calls.find(
      (c) => c.method === "GET" && c.url.includes("/api/schema-plans?"),
    );
    expect(listCall?.url).toContain("tableName=wo_alarm_record");
    expect(screen.getByText("待审核")).toBeTruthy();
    // 详情查询随列表就绪后才启用——等审核单块渲染
    await waitFor(() => {
      expect(screen.getByText(/审核单 SP-2026-0118/)).toBeTruthy();
    });
    expect(screen.getByText(/AddColumnChange/)).toBeTruthy();
    expect(screen.getByText(/checksum 3f9c0000/)).toBeTruthy();
    expect(screen.getByText(/alarm-form\(3\)/)).toBeTruthy();
    expect(screen.getByText(/ALTER TABLE/)).toBeTruthy();
  });

  it("点「批准」POST approve", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/schema-plans\/118$/, () => envelope(planDetail));
    stub.on("GET", /\/api\/schema-plans/, () => plansPage([planRow]));
    let approved = false;
    stub.on("POST", /\/api\/schema-plans\/118\/approve$/, () => {
      approved = true;
      return envelope({ ...planRow, status: "APPROVED" });
    });
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/plans",
      mounts: {
        "/design/tables/$tableKey/plans": <TablePlansPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "批准" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "批准" }));
    await waitFor(() => {
      expect(approved).toBe(true);
      expect(
        stub.calls.some(
          (c) => c.method === "POST" && c.url.endsWith("/api/schema-plans/118/approve"),
        ),
      ).toBe(true);
    });
  });

  it("驳回臂：inline 意见输入后 POST reject body {reason}", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/schema-plans\/118$/, () => envelope(planDetail));
    stub.on("GET", /\/api\/schema-plans/, () => plansPage([planRow]));
    let rejected = false;
    stub.on("POST", /\/api\/schema-plans\/118\/reject$/, () => {
      rejected = true;
      return envelope({ ...planRow, status: "REJECTED", rejectReason: "该列由主表承载" });
    });
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/plans",
      mounts: {
        "/design/tables/$tableKey/plans": <TablePlansPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "驳回（意见必填）" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "驳回（意见必填）" }));
    const input = screen.getByPlaceholderText("驳回意见（必填，留痕）") as HTMLInputElement;
    const confirm = screen.getByRole("button", { name: "确认驳回" }) as HTMLButtonElement;
    expect(confirm.disabled).toBe(true);
    fireEvent.change(input, { target: { value: "该列由主表承载" } });
    fireEvent.click(confirm);
    await waitFor(() => {
      expect(rejected).toBe(true);
    });
    const post = stub.calls.find(
      (c) => c.method === "POST" && c.url.endsWith("/api/schema-plans/118/reject"),
    );
    expect(post?.body).toEqual({ reason: "该列由主表承载" });
  });

  it("无方案空态（tables.plansEmpty）", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/schema-plans/, () => plansPage([]));
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/plans",
      mounts: {
        "/design/tables/$tableKey/plans": <TablePlansPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText(/暂无结构变更方案/)).toBeTruthy();
    });
    expect(screen.getByText("选择左侧方案查看审核单")).toBeTruthy();
  });

  it("方案分页：总数渲染 + 翻页触发带 page=2 请求（tableName 过滤随翻页保留）", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/schema-plans\/118$/, () => envelope(planDetail));
    stub.on("GET", /\/api\/schema-plans\/119$/, () => envelope(planDetail));
    stub.on("GET", /\/api\/schema-plans/, (url) => {
      const page = Number(new URL(url).searchParams.get("page") ?? "1");
      const rows = page === 1 ? [planRow] : [{ ...planRow, planId: 119, planNo: "SP-2026-0119" }];
      return envelope({ items: rows, page, size: 20, total: 21, totalPages: 2 });
    });
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/plans",
      mounts: {
        "/design/tables/$tableKey/plans": <TablePlansPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getAllByText("SP-2026-0118").length).toBeGreaterThan(0);
    });
    expect(screen.getByText("共 21 条")).toBeTruthy();
    // 翻页：第二次列表请求带 page=2 且 tableName 过滤参数保留
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getAllByText("SP-2026-0119").length).toBeGreaterThan(0);
    });
    const page2Call = stub.calls
      .filter((c) => c.method === "GET" && c.url.includes("/api/schema-plans?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
    expect(page2Call?.url).toContain("tableName=wo_alarm_record");
  });
});

describe("DDL 台账页（TableDdlLogsPage）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("GET ddl-change-logs 携带 tableName 参数 + 流水行渲染", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/ddl-change-logs/, () => plansPage([logRow]));
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/ddl-logs",
      mounts: {
        "/design/tables/$tableKey/ddl-logs": <TableDdlLogsPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("SP-2026-0101")).toBeTruthy();
    });
    const call = stub.calls.find(
      (c) => c.method === "GET" && c.url.includes("/api/ddl-change-logs?"),
    );
    expect(call?.url).toContain("tableName=wo_alarm_record");
    expect(screen.getByText("CREATE_TABLE")).toBeTruthy();
    expect(screen.getByText("SUCCESS")).toBeTruthy();
    expect(screen.getByText("tester")).toBeTruthy();
    expect(screen.getByText(/CREATE TABLE/)).toBeTruthy();
    expect(screen.getByText(/只追加/)).toBeTruthy();
  });

  it("无台账空态（tables.logsEmpty）", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/ddl-change-logs/, () => plansPage([]));
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/ddl-logs",
      mounts: {
        "/design/tables/$tableKey/ddl-logs": <TableDdlLogsPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("该表暂无 DDL 台账记录")).toBeTruthy();
    });
  });

  it("台账分页：总数渲染 + 翻页触发带 page=2 请求（tableName 过滤随翻页保留）", async () => {
    await initLocale();
    stub = stubFetch();
    stubTableDetail();
    stub.on("GET", /\/api\/ddl-change-logs/, (url) => {
      const page = Number(new URL(url).searchParams.get("page") ?? "1");
      const rows =
        page === 1
          ? [logRow]
          : [{ ...logRow, logId: 2, operation: "ADD_COLUMN", result: "FAILED" }];
      return envelope({ items: rows, page, size: 20, total: 21, totalPages: 2 });
    });
    renderWithRouter({
      initialPath: "/design/tables/wo_alarm_record/ddl-logs",
      mounts: {
        "/design/tables/$tableKey/ddl-logs": <TableDdlLogsPage />,
        "/design/tables": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("SP-2026-0101")).toBeTruthy();
    });
    expect(screen.getByText("共 21 条")).toBeTruthy();
    // 翻页：第二次请求带 page=2 且 tableName 过滤参数保留
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("ADD_COLUMN")).toBeTruthy();
    });
    const page2Call = stub.calls
      .filter((c) => c.method === "GET" && c.url.includes("/api/ddl-change-logs?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
    expect(page2Call?.url).toContain("tableName=wo_alarm_record");
  });
});
