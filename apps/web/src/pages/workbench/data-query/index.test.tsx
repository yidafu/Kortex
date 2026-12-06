// 数据查询页测试（§2-6：表族树分组 / schema 动态列生成 / 条件条 applied 分离 / 服务端分页 /
// 422 熔断错误呈现；POST 体经 runtimeClient onRequest 中间件捕获——stubFetch 记不到 Request 体）。
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { renderWithRouter } from "../../../test/render-with-router";
import { runtimeClient } from "../runtime-client";
import { WorkbenchDataQueryPage } from "./index";

/** 请求桩统一在 afterEach 恢复——旧实现把 restore 放在 it 末尾，断言先失败会污染后续用例。 */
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

const TABLES = [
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
  {
    tableName: "alarm_detail",
    displayName: "告警明细",
    status: "ACTIVE",
    role: "SUB",
    platform: false,
    currentStructureVersion: 1,
    ownerFormKey: "w1",
    driftStatus: "NOT_CHECKED",
    pendingPlanNo: null,
  },
  {
    tableName: "report_source",
    displayName: null,
    status: "ACTIVE",
    role: "MANAGED",
    platform: false,
    currentStructureVersion: 1,
    ownerFormKey: null,
    driftStatus: "NOT_CHECKED",
    pendingPlanNo: null,
  },
];

const SCHEMA = {
  tableName: "wo_alarm_record",
  tableType: "MAIN",
  level: 0,
  parentTable: null,
  formKey: "w1",
  schemaVersion: 2,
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
    {
      columnName: "biz_time",
      fieldKey: null,
      label: null,
      dataType: "datetime",
      pgType: "timestamptz",
      queryable: false,
      sortable: true,
    },
    {
      columnName: "active",
      fieldKey: "f2",
      label: "启用",
      dataType: "boolean",
      pgType: "boolean",
      queryable: true,
      sortable: false,
    },
    {
      columnName: "tags",
      fieldKey: "f3",
      label: "标签",
      dataType: "enum_multi",
      pgType: "varchar(255)",
      queryable: true,
      sortable: false,
    },
  ],
};

const ROWS_PAGE = {
  items: [
    {
      rowId: "r1",
      cells: { title: "管网告警", biz_time: "2026-11-14T08:30:00Z", active: "true", tags: "a,b" },
      businessKey: "WO-1",
      rowNo: 1,
      primary: true,
    },
  ],
  total: 45,
  page: 1,
  size: 20,
  totalPages: 3,
};

/** rows/query POST 体捕获（onRequest 中间件——Request 体 stubFetch 记不到） */
function captureRowsPosts() {
  const posts: { url: string; body: unknown }[] = [];
  runtimeClient.use({
    onRequest({ request }: { request: Request }) {
      if (request.method === "POST" && request.url.includes("/rows/query")) {
        const entry = { url: request.url, body: undefined as unknown };
        posts.push(entry);
        void request
          .clone()
          .text()
          .then((raw) => {
            entry.body = JSON.parse(raw);
          })
          .catch(() => undefined);
      }
      return undefined;
    },
  });
  return posts;
}

function renderPage(initialPath = "/workbench/data-query") {
  // 路由化改造后页面经 useSearch/navigate 读写 URL 状态（table/page/size 进 search）——
  // 测试走 renderWithRouter 内存路由挂载（stubFetch 请求桩 + 真导航）。
  return renderWithRouter({
    initialPath,
    mounts: {
      "/workbench/data-query": <WorkbenchDataQueryPage />,
      "/workbench/orders/$businessKey": <div>ORDER_DETAIL_STUB</div>,
    },
  });
}

beforeEach(async () => {
  await initLocale();
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

async function selectTableAndQuery(
  stub: ReturnType<typeof stubFetch>,
  rowsBody: unknown,
): Promise<void> {
  stub.on("GET", /\/api\/tables/, () =>
    envelope({ items: TABLES, page: 1, size: 200, total: 3, totalPages: 1 }),
  );
  stub.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () => envelope(SCHEMA));
  stub.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () =>
    envelope(rowsBody),
  );
  renderPage();
  await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
  fireEvent.click(screen.getByText("告警主表"));
  await waitFor(() => expect(screen.getByText("查询条件")).toBeTruthy());
  await waitFor(() => expect(screen.getByRole("button", { name: "添加条件" })).toBeTruthy());
  fireEvent.click(screen.getByRole("button", { name: "添加条件" }));
  await waitFor(() => expect(screen.getByLabelText("值")).toBeTruthy());
  fireEvent.change(screen.getByLabelText("值"), { target: { value: "x" } });
  fireEvent.click(screen.getByRole("button", { name: "查询" }));
  await waitFor(() => expect(screen.getByText("管网告警")).toBeTruthy());
}

describe("数据查询页", () => {
  it("表族树分组（MAIN 根 + 从表组）+ schema 动态列与单元格格式化", async () => {
    const stub = trackedStub();
    await selectTableAndQuery(stub, ROWS_PAGE);
    // 表树分组
    expect(screen.getByText("主表 / 工单表")).toBeTruthy();
    expect(screen.getByText("从表 / 关联 / 自管表")).toBeTruthy();
    expect(screen.getByText("告警明细")).toBeTruthy();
    // 动态列（schema 驱动）
    expect(screen.getByRole("columnheader", { name: "标题" })).toBeTruthy();
    expect(screen.getByRole("columnheader", { name: "启用" })).toBeTruthy();
    // 布尔本地化 + 时间截断 + 多值标签拆解
    expect(screen.getByText("是")).toBeTruthy();
    expect(screen.getByText("2026-11-14 08:30")).toBeTruthy();
    expect(screen.getByText("a")).toBeTruthy();
    expect(screen.getByText("b")).toBeTruthy();
  });

  it("条件条 draft/applied 分离：编辑不触发查询、应用快照提交（page → 1）", async () => {
    const stub = trackedStub();
    const posts = captureRowsPosts();
    await selectTableAndQuery(stub, ROWS_PAGE);
    // 选中表 = 无条件全集查询（POST#1）；apply 快照提交 = POST#2
    await waitFor(() => {
      expect(posts).toHaveLength(2);
      expect(posts[0]!.body).toMatchObject({});
      expect((posts[1]!.body as { conditions: unknown[] }).conditions).toEqual([
        { field: "title", op: "EQ", values: ["x"] },
      ]);
    });
    // 草稿编辑（不进 queryKey——不触发新查询）
    fireEvent.change(screen.getByLabelText("值"), { target: { value: "y" } });
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(posts).toHaveLength(2);
    // 再应用 → 新快照提交
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      expect(posts).toHaveLength(3);
      expect((posts[2]!.body as { conditions: unknown[] }).conditions).toEqual([
        { field: "title", op: "EQ", values: ["y"] },
      ]);
    });
  });

  it("服务端分页：total/totalPages 驱动翻页（page=2 换键）", async () => {
    const stub = trackedStub();
    const posts = captureRowsPosts();
    await selectTableAndQuery(stub, ROWS_PAGE);
    expect(screen.getByText("共 45 行")).toBeTruthy();
    expect(screen.getByText("第 1 / 3 页")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("第 2 / 3 页")).toBeTruthy();
    });
    await waitFor(() => {
      expect(posts.some((post) => post.url.includes("page=2"))).toBe(true);
    });
  });

  it("422 熔断错误呈现（信封 message 直显）", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({ items: TABLES, page: 1, size: 200, total: 3, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () => envelope(SCHEMA));
    stub.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () => ({
      status: 422,
      body: { code: 42201, message: "条件数超限", data: null, traceId: "t" },
    }));
    renderPage();
    await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
    fireEvent.click(screen.getByText("告警主表"));
    await waitFor(() => expect(screen.getByText("查询条件")).toBeTruthy());
    await waitFor(() => expect(screen.getByRole("button", { name: "添加条件" })).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "添加条件" }));
    await waitFor(() => expect(screen.getByLabelText("值")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("值"), { target: { value: "x" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      expect(screen.getByText(/条件数超限/)).toBeTruthy();
    });
  });

  it("条件行未完成 → apply 阻断（矩阵前置校验）", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({ items: TABLES, page: 1, size: 200, total: 3, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () => envelope(SCHEMA));
    let queryCalls = 0;
    stub.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () => {
      queryCalls += 1;
      return envelope(ROWS_PAGE);
    });
    renderPage();
    await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
    fireEvent.click(screen.getByText("告警主表"));
    await waitFor(() => expect(screen.getByText("查询条件")).toBeTruthy());
    await waitFor(() => expect(screen.getByRole("button", { name: "添加条件" })).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "添加条件" }));
    await waitFor(() => expect(screen.getByLabelText("值")).toBeTruthy());
    await waitFor(() => expect(queryCalls).toBe(1));
    const apply = screen.getByRole("button", { name: "查询" }) as HTMLButtonElement;
    expect(apply.disabled).toBe(true);
    fireEvent.click(apply);
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(queryCalls).toBe(1);
  });

  it("URL 状态：table/page/size 进 search——分页翻页换键（listSearch.tab 位承载表名）", async () => {
    const stub = trackedStub();
    const posts = captureRowsPosts();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({ items: TABLES, page: 1, size: 200, total: 3, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () => envelope(SCHEMA));
    stub.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () =>
      envelope(ROWS_PAGE),
    );
    const { router } = renderPage();
    await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
    fireEvent.click(screen.getByText("告警主表"));
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ tab: "wo_alarm_record" });
    });
    await waitFor(() => expect(screen.getByText("管网告警")).toBeTruthy());
    // @kortex/ui Pagination 翻页 → search.page
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(router.state.location.search).toMatchObject({ tab: "wo_alarm_record", page: 2 });
    });
    await waitFor(() => {
      expect(posts.some((post) => post.url.includes("page=2"))).toBe(true);
    });
    // 直载 URL（可分享/可刷新语义）——初始 tab 直进
    cleanup();
    const stub2 = trackedStub();
    const posts2 = captureRowsPosts();
    stub2.on("GET", /\/api\/tables/, () =>
      envelope({ items: TABLES, page: 1, size: 200, total: 3, totalPages: 1 }),
    );
    stub2.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () => envelope(SCHEMA));
    stub2.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () =>
      envelope(ROWS_PAGE),
    );
    renderPage("/workbench/data-query?tab=wo_alarm_record&page=1&size=20");
    await waitFor(() => {
      expect(posts2.length).toBeGreaterThanOrEqual(1);
    });
    await waitFor(() => expect(screen.getByText("管网告警")).toBeTruthy());
  });

  it("左树搜索 + E2E 数据卫生：关键词客户端过滤、e2e 表默认隐藏", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({
        items: [
          ...TABLES,
          {
            tableName: "k2_e2e_alarm",
            displayName: "E2E 全链审批表",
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
        total: 4,
        totalPages: 1,
      }),
    );
    renderPage();
    await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
    // E2E 命名空间默认隐藏（树按钮显示 displayName）
    expect(screen.queryByText("E2E 全链审批表")).toBeNull();
    // 树搜索命中
    fireEvent.change(screen.getByLabelText("搜索表名 / 显示名"), {
      target: { value: "告警明细" },
    });
    await waitFor(() => {
      expect(screen.queryByText("告警主表")).toBeNull();
    });
    expect(screen.getByText("告警明细")).toBeTruthy();
    // 清空搜索后开 E2E 开关（关键词过滤与 E2E 过滤叠加——先复原全集再验证开关）
    fireEvent.change(screen.getByLabelText("搜索表名 / 显示名"), { target: { value: "" } });
    await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "显示测试数据" }));
    await waitFor(() => expect(screen.getByText("E2E 全链审批表")).toBeTruthy());
  });

  it("行点击只读详情抽屉：全字段 Dialog（临时任务浮层承载）", async () => {
    const stub = trackedStub();
    stub.on("GET", /\/api\/tables/, () =>
      envelope({ items: TABLES, page: 1, size: 200, total: 3, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/form-data\/tables\/wo_alarm_record\/schema$/, () => envelope(SCHEMA));
    stub.on("POST", /\/api\/form-data\/tables\/wo_alarm_record\/rows\/query/, () =>
      envelope(ROWS_PAGE),
    );
    renderPage();
    await waitFor(() => expect(screen.getByText("告警主表")).toBeTruthy());
    fireEvent.click(screen.getByText("告警主表"));
    await waitFor(() => expect(screen.getByText("管网告警")).toBeTruthy());
    fireEvent.click(screen.getByText("管网告警"));
    // 抽屉：schema 全列投影 + 列名注记（表名在条件卡 hint 与抽屉 hint 双现——getAll）
    await waitFor(() => expect(screen.getByText("行详情")).toBeTruthy());
    expect(screen.getAllByText("wo_alarm_record").length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText("标题").length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText("管网告警").length).toBeGreaterThanOrEqual(2);
    // 时间值在网格单元格与抽屉双现
    expect(screen.getAllByText("2026-11-14 08:30").length).toBeGreaterThanOrEqual(2);
  });
});
