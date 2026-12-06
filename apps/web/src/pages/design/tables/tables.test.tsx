import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { TableCreatePage } from "./create-page";
import { TableDdlLogsPage } from "./logs-page";
import { TableModelingPage } from "./modeling-page";
import { TablePlansPage } from "./plans-page";
import { TablesListPage } from "./index";

// 表建模器四页路由化组件测试（stubFetch 只桩 fetch 层，表单设计器核心设计 §2-6 口径）。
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

describe("新建表页（TableCreatePage）", () => {
  afterEach(() => {
    stub.restore();
  });

  /** 表名占用预检的注册中心清单（GET /tables?page=1&size=200） */
  const stubRegistry = (names: string[]): void => {
    stub.on("GET", /\/api\/tables\?/, () =>
      envelope({
        items: names.map(tableEntry),
        page: 1,
        size: 200,
        total: names.length,
        totalPages: 1,
      }),
    );
  };

  const mountCreate = () =>
    renderWithRouter({
      initialPath: "/design/tables/new",
      mounts: {
        "/design/tables/new": (
          <>
            <TableCreatePage />
            <ToastHost />
          </>
        ),
        "/design/tables/$tableKey": (
          <>
            <div data-testid="modeling-dest" />
            <ToastHost />
          </>
        ),
        "/design/tables": <div data-testid="list-dest" />,
      },
    });

  const postCalls = () =>
    stub.calls.filter((c) => c.method === "POST" && c.url.endsWith("/api/tables"));

  it("初始态：唯一 H1 + 角色中文映射（原始枚举不上屏）+ 平台主键行 + 链接列补全提示 + DDL 预览", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry(["wo_alarm_record"]);
    mountCreate();
    // RouterProvider 首挂载异步完成路由匹配——先等页面框架就绪再断言
    expect(await screen.findAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("heading", { level: 1 })?.textContent).toBe("新建表");
    // 角色下拉：四个选项均为中文，屏面无 MAIN / SUB 等原始枚举
    const role = screen.getByLabelText("表组角色") as HTMLSelectElement;
    expect([...role.options].map((option) => option.textContent)).toEqual([
      "主表",
      "子表",
      "托管表",
      "关联表",
    ]);
    for (const raw of ["MAIN", "SUB", "MANAGED", "ASSOC"]) {
      expect(screen.queryByText(raw)).toBeNull();
    }
    // 平台注入主键以只读行示明（表单数据按 business_key 归属工单——主表缺列即提示补全）
    expect(screen.getByText("平台注入主键，自增生成的行标识")).toBeTruthy();
    expect(screen.getByText("id")).toBeTruthy();
    expect(screen.getByRole("button", { name: "补全 business_key 列" })).toBeTruthy();
    expect(screen.getByText(/CREATE TABLE/).textContent).toContain(
      "id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY",
    );
    // 未触碰未提交：不预先标红
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("表名即时校验：非法形态 / 占用 / 可用三态随输入切换", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry(["wo_alarm_record"]);
    mountCreate();
    const name = await screen.findByLabelText("表名");
    fireEvent.change(name, { target: { value: "Bad-Name" } });
    expect(
      screen.getByText("「Bad-Name」须以小写字母开头，仅含小写字母、数字、下划线，最长 63 个字符"),
    ).toBeTruthy();
    fireEvent.change(name, { target: { value: "wo_alarm_record" } });
    await waitFor(() => {
      expect(screen.getByText("表名「wo_alarm_record」已被占用")).toBeTruthy();
    });
    fireEvent.change(name, { target: { value: "wo_free_table" } });
    await waitFor(() => {
      expect(screen.getByText("表名可用")).toBeTruthy();
    });
    expect(screen.queryByText(/已被占用/)).toBeNull();
  });

  it("本地校验拦截：空表单提交不发请求，标红必填并聚焦首个问题", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    mountCreate();
    fireEvent.click(await screen.findByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(screen.getByText("请填写表名")).toBeTruthy();
      expect(screen.getByText("列名：请填写列名")).toBeTruthy();
    });
    expect(screen.getByText(/2 项待修正/)).toBeTruthy();
    expect(postCalls()).toHaveLength(0);
    expect(document.activeElement).toBe(screen.getByLabelText("表名"));
  });

  it("本地校验拦截：平台主键重名 + 保留字 + 标度越界——不外发必败请求", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_point" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "id" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 注释"), { target: { value: "续行" } });
    fireEvent.keyDown(screen.getByLabelText("第 1 列 · 注释"), { key: "Enter" });
    // Enter 续行：新增第 2 行并自动聚焦其列名
    const second = await screen.findByLabelText("第 2 列 · 列名");
    await waitFor(() => {
      expect(document.activeElement).toBe(second);
    });
    fireEvent.change(second, { target: { value: "order" } });
    fireEvent.change(screen.getByLabelText("第 2 列 · 类型"), { target: { value: "decimal" } });
    fireEvent.change(screen.getByLabelText("第 2 列 · 标度"), { target: { value: "30" } });
    expect(screen.getByText("列名：id 为平台自动注入的主键列，无需手工定义")).toBeTruthy();
    expect(screen.getByText("列名：「order」是数据库保留字，请更换")).toBeTruthy();
    expect(screen.getByText("标度：须为不大于精度的非负整数")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    expect(postCalls()).toHaveLength(0);
  });

  it("补全链接列 + 索引行：business_key 非空入载荷，索引名按表名与索引列自动补全", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    stub.on("POST", /\/api\/tables$/, () => envelope(tableDef("wo_point")));
    mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_point" } });
    // 初始空白行被补全列原地替换（不留必填空行），提示条随之消失
    fireEvent.click(screen.getByRole("button", { name: "补全 business_key 列" }));
    await waitFor(() => {
      expect(screen.queryByRole("button", { name: "补全 business_key 列" })).toBeNull();
    });
    expect(screen.queryByLabelText("第 2 列 · 列名")).toBeNull();
    expect(screen.getByLabelText("第 1 列 · 列名")).toHaveProperty("value", "business_key");
    // 主表：链接列索引为唯一索引；索引名留空 = 自动命名
    expect((screen.getByLabelText("第 1 个索引 · 唯一") as HTMLInputElement).checked).toBe(true);
    expect(screen.getByLabelText("第 1 个索引 · 索引名")).toHaveProperty(
      "placeholder",
      "自动：uk_wo_point_business_key",
    );
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(postCalls()).toHaveLength(1);
    });
    expect(postCalls()[0]?.body).toEqual({
      tableName: "wo_point",
      displayName: null,
      role: "MAIN",
      columns: [
        {
          columnName: "business_key",
          columnType: "varchar",
          length: 64,
          precision: null,
          scale: null,
          nullable: false,
          comment: "关联工单业务号（平台写入）",
        },
      ],
      indexes: [{ indexName: "uk_wo_point_business_key", unique: true, columns: ["business_key"] }],
    });
    expect(postCalls()[0]?.headers["idempotency-key"]).toBeTruthy();
  });

  it("提交成功：toast 反馈 + 跳该表结构页（载荷形态）", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    stub.on("POST", /\/api\/tables$/, () => envelope(tableDef("wo_new_table")));
    const { router } = mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_new_table" } });
    fireEvent.change(screen.getByLabelText("显示名"), { target: { value: "新表" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "record_id" } });
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(postCalls()).toHaveLength(1);
    });
    expect(postCalls()[0]?.body).toEqual({
      tableName: "wo_new_table",
      displayName: "新表",
      role: "MAIN",
      columns: [
        {
          columnName: "record_id",
          columnType: "varchar",
          length: 64,
          precision: null,
          scale: null,
          nullable: true,
          comment: null,
        },
      ],
      indexes: [],
    });
    // 路由切换瞬间创建页与目标页的 Host 并存——在途提示两处同显，断言存在性即可
    expect(
      (await screen.findAllByText("草稿表已创建——生成方案并审核执行后生效")).length,
    ).toBeGreaterThan(0);
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/wo_new_table");
    });
  });

  it("索引行校验：引用未定义的列即报；修正后以自动名入载荷", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    stub.on("POST", /\/api\/tables$/, () => envelope(tableDef("wo_device")));
    mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_device" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "device_no" } });
    // 子表角色：链接列提示条仍在；切到关联表（只读引用）即不提示
    fireEvent.change(screen.getByLabelText("表组角色"), { target: { value: "ASSOC" } });
    expect(screen.queryByRole("button", { name: "补全 business_key 列" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "添加索引" }));
    fireEvent.change(screen.getByLabelText("第 1 个索引 · 索引列"), {
      target: { value: "device_no, ghost_col" },
    });
    expect(screen.getByText("索引列：未定义的列：ghost_col")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("第 1 个索引 · 索引列"), {
      target: { value: "device_no" },
    });
    expect(screen.queryByRole("alert")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(postCalls()).toHaveLength(1);
    });
    expect(postCalls()[0]?.body).toMatchObject({
      role: "ASSOC",
      indexes: [{ indexName: "idx_wo_device_device_no", unique: false, columns: ["device_no"] }],
    });
  });

  it("服务端驳回：42248 明细归位到列定义卡，表名重名 40926 定位到表名字段", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    // 同一路由先答 42248 明细、后答 40926 表名重名（桩取首个命中路由——以可变应答切换）
    let reply: ReturnType<typeof stub.on> extends never ? never : object = {
      status: 422,
      body: {
        code: 42248,
        message: "建模定义非法（1 项）",
        data: [{ field: "columnName", message: "列名须为 snake_case 标识符：Bad" }],
        traceId: "test",
      },
    };
    stub.on("POST", /\/api\/tables$/, () => reply);
    mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_point" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "point_code" } });
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(screen.getByText("创建失败：建模定义非法（1 项）（42248）")).toBeTruthy();
    });
    expect(screen.getByText("· 列名须为 snake_case 标识符：Bad")).toBeTruthy();
    // 修正后重提：服务端改答表名重名——定位到表名字段（本地预检未命中时由服务端兜底）
    reply = {
      status: 409,
      body: { code: 40926, message: "表已存在：wo_point", data: null, traceId: "test" },
    };
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "point_code2" } });
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(screen.getByText("表已存在：wo_point")).toBeTruthy();
    });
    expect(screen.getByText("创建失败：表已存在：wo_point（40926）")).toBeTruthy();
  });

  it("未保存离开拦截：初始态取消直接返回表清单（不弹确认）", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    const { router } = mountCreate();
    fireEvent.click(await screen.findByRole("button", { name: "取消" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables");
    });
    expect(screen.queryByText("放弃未保存的表定义？")).toBeNull();
  });

  it("未保存离开拦截：有改动先确认——留下原地不动，放弃才离开；创建成功后的跳转不被拦", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    stub.on("POST", /\/api\/tables$/, () => envelope(tableDef("wo_device")));
    const { router } = mountCreate();
    const name = await screen.findByLabelText("表名");
    fireEvent.change(name, { target: { value: "wo_device" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "device_no" } });
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    await screen.findByText("放弃未保存的表定义？");
    fireEvent.click(screen.getByRole("button", { name: "继续编辑" }));
    await waitFor(() => {
      expect(screen.queryByText("放弃未保存的表定义？")).toBeNull();
    });
    expect(router.state.location.pathname).toBe("/design/tables/new");
    // 输入保留（未因拦截丢失）
    expect(screen.getByLabelText("表名")).toHaveProperty("value", "wo_device");
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    await screen.findByText("放弃未保存的表定义？");
    fireEvent.click(screen.getByRole("button", { name: "放弃并离开" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables");
    });
    // 回到新建页重填并提交：创建成功后的跳转不触发离开拦截
    const again = mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_device" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "device_no" } });
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(again.router.state.location.pathname).toBe("/design/tables/wo_device");
    });
    expect(screen.queryByText("放弃未保存的表定义？")).toBeNull();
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
