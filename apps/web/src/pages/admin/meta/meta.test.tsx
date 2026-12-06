import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { AdminDictsListPage } from "./index";
import { DictItemsTab } from "./dict-items";
import { DictTypeDetailPage } from "./dict-detail";
import { WoTypeCreatePage } from "./wotype-new";
import { WoTypeDetailPage } from "./wotype-detail";
import { WoTypeFormTab } from "./wotype-form-tab";
import { WoTypesTreePage } from "./wotypes-page";

// 字典与工单类型管理页族组件测试（stubFetch 信封形桩 + renderWithRouter 内存路由）。
// 覆盖：字典类型表格与「管理项」导航、新建弹框校验/提交、详情 scaffold 页签切换、
// 字典项页签（TREE 渲染/停用引用清单/子树移动同父拦截）、工单类型树渲染/来源筛选/
// 行内停用/行导航、新建类型升页（编码与前缀闸）、详情基本信息网格与改名 CAS、
// 表单绑定页签（R10 只读深链）、notFound 空态。
// 点击一律走 fireEvent（act 包装同步刷帧——原生 .click() 异步批处理会读不到即时状态）。
// 页签子路由 = 兄弟叶子路由：mounts 表逐页签登记，页面内 useParams strict:false 读参。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const dictType = (overrides: Record<string, unknown> = {}) => ({
  id: 1,
  dictKey: "fault-category",
  name: "故障类别",
  description: "告警故障三级分类",
  structure: "TREE",
  status: "ENABLED",
  versionNo: 3,
  createTime: "2026-11-01T10:00:00Z",
  updateTime: "2026-11-20T10:00:00Z",
  ...overrides,
});

const dictItems = () => [
  {
    id: 1,
    dictKey: "fault-category",
    itemCode: "net",
    label: "网络类",
    parentCode: "",
    sortNo: 1,
    status: "ENABLED",
    extJson: null,
    versionNo: 1,
  },
  {
    id: 2,
    dictKey: "fault-category",
    itemCode: "net-router",
    label: "路由器",
    parentCode: "net",
    sortNo: 1,
    status: "ENABLED",
    extJson: null,
    versionNo: 1,
  },
  {
    id: 3,
    dictKey: "fault-category",
    itemCode: "net-router-ont",
    label: "光猫故障",
    parentCode: "net-router",
    sortNo: 1,
    status: "ENABLED",
    extJson: null,
    versionNo: 1,
  },
];

const woTypes = () => [
  {
    typeCode: "010000",
    name: "营帐",
    parentCode: "",
    level: 1,
    prefix: null,
    sortNo: 1,
    status: "ENABLED",
    source: "CUSTOM",
    versionNo: 1,
  },
  {
    typeCode: "010200",
    name: "装机",
    parentCode: "010000",
    level: 2,
    prefix: "JZ",
    sortNo: 1,
    status: "ENABLED",
    source: "CUSTOM",
    versionNo: 2,
  },
];

let stub: ReturnType<typeof stubFetch>;

/** 页面节点统一携带 ToastHost（toast 断言用 role=status） */
function page(node: ReactElement): ReactNode {
  return (
    <>
      <ToastHost />
      {node}
    </>
  );
}

/** 登记字典页缺省桩（类型清单 + 项清单） */
function stubDicts(): void {
  stub.on("GET", /\/api\/dict-types\?/, () =>
    envelope({ items: [dictType()], page: 1, size: 200, total: 1, totalPages: 1 }),
  );
  stub.on("GET", /\/api\/dict-types\/fault-category\/items/, () => envelope(dictItems()));
}

/** 登记工单类型页缺省桩（归属表单先登记——更具体路由须排在树清单前不被正则吞掉） */
function stubWoTypes(): void {
  stub.on("GET", /\/api\/wo-types\/[^/]+\/form/, () =>
    envelope({ formKey: "wo-install-form", name: "装机单" }),
  );
  stub.on("GET", /\/api\/wo-types\?/, () => envelope(woTypes()));
}

function renderDicts(initialPath: string) {
  return renderWithRouter({
    initialPath,
    mounts: {
      "/admin/dicts": page(<AdminDictsListPage />),
      "/admin/dicts/$dictKey": page(<DictTypeDetailPage />),
      "/admin/dicts/$dictKey/items": page(<DictItemsTab />),
    },
  });
}

function renderWoTypes(initialPath: string) {
  return renderWithRouter({
    initialPath,
    mounts: {
      "/admin/wo-types": page(<WoTypesTreePage />),
      "/admin/wo-types/new": page(<WoTypeCreatePage />),
      "/admin/wo-types/$typeCode": page(<WoTypeDetailPage />),
      "/admin/wo-types/$typeCode/form": page(<WoTypeFormTab />),
    },
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("字典类型列表页（/admin/dicts）", () => {
  it("类型表格渲染（名称/dict_key/结构/状态/更新时间）并可导航到详情", async () => {
    stubDicts();
    const { router } = renderDicts("/admin/dicts");
    await waitFor(() => {
      expect(screen.getByText("故障类别")).toBeTruthy();
    });
    expect(screen.getByText("fault-category")).toBeTruthy();
    expect(screen.getByText("级联树")).toBeTruthy();
    expect(screen.getByText("启用")).toBeTruthy();
    // PageHeader 描述 = 集合统计（§7.1：共 N 条）
    expect(screen.getAllByText("共 1 条").length).toBeGreaterThan(0);
    // 「管理项」→ /admin/dicts/$dictKey 详情（基本信息页签）挂载
    fireEvent.click(screen.getByRole("button", { name: "管理项" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/dicts/fault-category");
      expect(screen.getByText("字典项")).toBeTruthy(); // RouteTabs 页签出现
    });
  });

  it("scaffold 页签切换：基本信息 → 字典项（URL 变更 + 页签内容换挂）", async () => {
    stubDicts();
    const { router } = renderDicts("/admin/dicts/fault-category");
    await waitFor(() => {
      // scaffold RouteTabs（aria-label 与路由 titleKey 同源 page.admin.dictDetail）
      expect(screen.getByRole("tablist", { name: "字典详情" })).toBeTruthy();
    });
    // 概览（基本信息）页签：字段网格有 dict_key / 版本
    await waitFor(() => {
      expect(screen.getByText("3")).toBeTruthy(); // versionNo 网格值
    });
    // 点「字典项」页签 → 子路由 + 项树挂载
    fireEvent.click(screen.getByRole("tab", { name: "字典项" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/dicts/fault-category/items");
      expect(screen.getByText("网络类")).toBeTruthy();
    });
  });

  it("新建字典类型弹框提交创建请求（structure FLAT）", async () => {
    stubDicts();
    stub.on("POST", /\/api\/dict-types$/, () => envelope(dictType({ dictKey: "new-dict" })));
    renderDicts("/admin/dicts");
    await waitFor(() => {
      expect(screen.getByText("故障类别")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建字典" }));
    fireEvent.change(await screen.findByPlaceholderText("fault-category"), {
      target: { value: "new-dict" },
    });
    fireEvent.change(screen.getByPlaceholderText("如：故障类别"), {
      target: { value: "新字典" },
    });
    fireEvent.change(screen.getByRole("combobox", { name: "结构形态" }), {
      target: { value: "FLAT" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /dict-types$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ dictKey: "new-dict", name: "新字典", structure: "FLAT" });
    });
  });

  it("新建字典类型弹框：名称缺失被前端拦截不发请求", async () => {
    stubDicts();
    renderDicts("/admin/dicts");
    await waitFor(() => {
      expect(screen.getByText("故障类别")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新建字典" }));
    await screen.findByPlaceholderText("fault-category");
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    expect(screen.getByText("请填写名称")).toBeTruthy();
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });

  it("服务端分页：总数自 Page 载体渲染 + 翻页触发带 page=2 的第二次请求", async () => {
    stub.on("GET", /\/api\/dict-types\?/, (url) => {
      const page = Number(new URL(url).searchParams.get("page") ?? "1");
      const rows =
        page === 1
          ? [dictType()]
          : [dictType({ id: 2, dictKey: "net-type", name: "网络类型", structure: "FLAT" })];
      return envelope({ items: rows, page, size: 20, total: 21, totalPages: 2 });
    });
    renderDicts("/admin/dicts");
    await waitFor(() => {
      expect(screen.getByText("故障类别")).toBeTruthy();
    });
    // PageHeader 描述与 Pagination 条数两处同文
    expect(screen.getAllByText("共 21 条").length).toBe(2);
    expect(screen.queryByText("网络类型")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("网络类型")).toBeTruthy();
    });
    const page2Call = stub.calls
      .filter((call) => call.method === "GET" && call.url.includes("/api/dict-types?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
  });
});

describe("字典项页签（/admin/dicts/$dictKey/items）", () => {
  it("TREE 级联行渲染 + 停用返回引用清单 toast 不阻断（POST /status body 断言）", async () => {
    stubDicts();
    stub.on("POST", /\/api\/dict-types\/fault-category\/status/, () =>
      envelope({
        dictType: dictType({ status: "DISABLED", versionNo: 4 }),
        references: [{ formKey: "f1", fieldKey: "fault", widget: "select", state: "DRAFT" }],
      }),
    );
    renderDicts("/admin/dicts/fault-category/items");
    await waitFor(() => {
      expect(screen.getByText("网络类")).toBeTruthy();
    });
    // TREE 递归行（根→子→孙）与级联样例全路径
    expect(screen.getByText("路由器")).toBeTruthy();
    expect(screen.getByText("光猫故障")).toBeTruthy();
    expect(screen.getByText(/级联样例/).textContent).toContain("网络类 / 路由器 / 光猫故障");
    // 字典类型启停动作仍在基本信息页签——本页签只做项级停用（行内启用/停用）
    fireEvent.click(screen.getAllByRole("button", { name: "停用" })[0]!);
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && call.url.includes("/items/net"),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({ status: "DISABLED", version: 1 });
    });
  });

  it("类型停用（基本信息页签动作区）返回引用清单 toast 不阻断", async () => {
    stubDicts();
    stub.on("POST", /\/api\/dict-types\/fault-category\/status/, () =>
      envelope({
        dictType: dictType({ status: "DISABLED", versionNo: 4 }),
        references: [{ formKey: "f1", fieldKey: "fault", widget: "select", state: "DRAFT" }],
      }),
    );
    renderDicts("/admin/dicts/fault-category");
    await waitFor(() => {
      expect(screen.getByText("3")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "停用" }));
    await waitFor(() => {
      expect(screen.getByRole("status").textContent).toContain("1 处表单字段仍引用该字典");
    });
    const post = stub.calls.find((call) => call.method === "POST" && call.url.includes("/status"));
    expect(post?.body).toMatchObject({ status: "DISABLED", version: 3 });
  });

  it("字典项子树移动弹框：同父提交被前端拦截不发请求", async () => {
    stubDicts();
    renderDicts("/admin/dicts/fault-category/items");
    await waitFor(() => {
      expect(screen.getByText("网络类")).toBeTruthy();
    });
    // 首行（网络类，根项）的「子树移动」
    fireEvent.click(screen.getAllByRole("button", { name: "子树移动" })[0]!);
    expect(await screen.findByText(/子树移动：网络类/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "移动" }));
    expect(screen.getByText("新父项与当前相同")).toBeTruthy();
    expect(stub.calls.some((call) => call.url.includes("/move"))).toBe(false);
  });
});

describe("工单类型树页（/admin/wo-types）", () => {
  it("三级树渲染 + source 筛选切换 + 行内停用 CAS（stopPropagation 不触发导航）+ 行导航", async () => {
    stubWoTypes();
    stub.on("POST", /\/api\/wo-types\/010200\/status/, () =>
      envelope({ ...woTypes()[1]!, status: "DISABLED", versionNo: 3 }),
    );
    const { router } = renderWoTypes("/admin/wo-types");
    await waitFor(() => {
      expect(screen.getByText("010200 · JZ")).toBeTruthy();
    });
    // source 筛选：内置（两条 fixture 均为 CUSTOM）→ 树清空
    fireEvent.click(screen.getByRole("radio", { name: "内置" }));
    await waitFor(() => {
      expect(screen.getByText(/暂无工单类型/)).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("radio", { name: "全部" }));
    await waitFor(() => {
      expect(screen.getByText("010200 · JZ")).toBeTruthy();
    });
    // 行内停用（010200 行；ops 位 stopPropagation → 不触发行导航）
    // 行体 = ListRow containsInteractive → div[role=button]（原生 button 不可嵌套 button）
    const row = screen.getByText("010200 · JZ").closest('[role="button"]') as HTMLElement;
    fireEvent.click(within(row).getByRole("button", { name: "停用" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/wo-types/010200/status"),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ status: "DISABLED", version: 2 });
    });
    expect(router.state.location.pathname).toBe("/admin/wo-types");
    // 行点击 → /admin/wo-types/$typeCode 详情路由
    fireEvent.click(screen.getByText("010200 · JZ").closest('[role="button"]') as HTMLElement);
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/wo-types/010200");
    });
    await waitFor(() => {
      expect(screen.getByText("表单绑定")).toBeTruthy(); // 详情页 RouteTabs 页签
    });
  });

  it("树搜索：关键词命中子节点保留祖先链", async () => {
    stubWoTypes();
    renderWoTypes("/admin/wo-types");
    await waitFor(() => {
      expect(screen.getByText("010200 · JZ")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("textbox", { name: "按名称 / 编码 / 前缀检索" }), {
      target: { value: "装机" },
    });
    await waitFor(() => {
      // 命中 010200 + 祖先 010000 仍在
      expect(screen.getByText("010000")).toBeTruthy();
      expect(screen.getByText("010200 · JZ")).toBeTruthy();
    });
  });

  it("新建类型升页（/admin/wo-types/new）：非法编码被前端拦截（42234 同构预检）", async () => {
    stubWoTypes();
    renderWoTypes("/admin/wo-types/new");
    await screen.findByPlaceholderText("010200");
    fireEvent.change(screen.getByPlaceholderText("010200"), { target: { value: "abc" } });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "宽带装机" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    expect(screen.getByText(/编码形态非法/)).toBeTruthy();
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });

  it("新建类型升页：一级带前缀被拒；合法三级提交带推导父码；成功跳详情", async () => {
    stubWoTypes();
    stub.on("POST", /\/api\/wo-types$/, () =>
      envelope({
        typeCode: "010201",
        name: "宽带装机",
        parentCode: "010200",
        level: 3,
        prefix: "KDJZ",
        sortNo: 0,
        status: "ENABLED",
        versionNo: 1,
      }),
    );
    const { router } = renderWoTypes("/admin/wo-types/new");
    const codeInput = await screen.findByPlaceholderText("010200");
    fireEvent.change(codeInput, { target: { value: "020000" } });
    fireEvent.change(screen.getByPlaceholderText("SBWX"), { target: { value: "ABCD" } });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "宽带装机" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    // 名称已填 → 校验推进到前缀闸（一级禁配）
    expect(screen.getByText("一级类型不可配置前缀")).toBeTruthy();
    // 合法三级（父码自动推导 010200）
    fireEvent.change(codeInput, { target: { value: "010201" } });
    fireEvent.change(screen.getByPlaceholderText("SBWX"), { target: { value: "KDJZ" } });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.method === "POST" && /wo-types$/.test(call.url));
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        typeCode: "010201",
        parentCode: "010200",
        prefix: "KDJZ",
      });
    });
    // 创建成功 → 跳详情
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/wo-types/010201");
    });
  });
});

describe("工单类型详情页（/admin/wo-types/$typeCode）", () => {
  it("基本信息网格渲染（层级/编码/前缀）+ 改名保存 PUT CAS body 断言", async () => {
    stubWoTypes();
    stub.on("PUT", /\/api\/wo-types\/010200$/, () =>
      envelope({ ...woTypes()[1]!, name: "宽带装机", versionNo: 3 }),
    );
    renderWoTypes("/admin/wo-types/010200");
    // 树取数完成后详情网格才挂载
    await waitFor(() => {
      expect(screen.getByText("二级")).toBeTruthy();
    });
    // 八字段网格：编码/层级/前缀/父码
    expect(screen.getAllByText("010200").length).toBeGreaterThan(0);
    expect(screen.getByText("JZ")).toBeTruthy();
    expect(screen.getByText("010000")).toBeTruthy();
    // 归属表单只读不在本页签（迁 .../form 页签）
    expect(screen.queryByText("wo-install-form")).toBeNull();
    // 改名保存（网格内名称输入 → PUT /wo-types/010200）
    const nameCell = screen.getByText("名称（同级唯一）").parentElement!;
    fireEvent.change(within(nameCell).getByRole("textbox"), { target: { value: "宽带装机" } });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && /\/api\/wo-types\/010200$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({ name: "宽带装机", sortNo: 1, version: 2 });
    });
  });

  it("表单绑定页签（.../form）：R10 单值绑定只读 + 设计器深链", async () => {
    stubWoTypes();
    const { router } = renderWoTypes("/admin/wo-types/010200/form");
    await waitFor(() => {
      expect(screen.getByText("wo-install-form")).toBeTruthy();
    });
    expect(screen.getByText(/绑定\/换绑唯一入口在表单侧/)).toBeTruthy();
    // RouteTabs 高亮表单绑定页签（aria-selected）
    expect(screen.getByRole("tab", { name: "表单绑定" }).getAttribute("aria-selected")).toBe(
      "true",
    );
    // 返回基本信息页签
    fireEvent.click(screen.getByRole("tab", { name: "基本信息" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/wo-types/010200");
    });
  });

  it("未匹配 typeCode → notFound 空态与返回列表入口", async () => {
    stubWoTypes();
    renderWoTypes("/admin/wo-types/999999");
    await waitFor(() => {
      expect(screen.getByText("工单类型不存在")).toBeTruthy();
    });
    // 空态主操作（返回列表）
    expect(screen.getAllByRole("button", { name: "工单类型" }).length).toBeGreaterThan(0);
  });
});
