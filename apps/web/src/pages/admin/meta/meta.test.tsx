import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement } from "react";
import { AdminMetaPage } from "./index";

// 字典与工单类型管理页组件测试（stubFetch 信封形桩 + stylexForTest——组件测试只桩 fetch 层，
// 表单设计器核心设计 §2-6 口径）。覆盖：类型清单/TREE 渲染、两页签切换、新建弹框前端校验
// 与提交、移动弹框同父拦截、类型停用引用清单提示、工单类型树与启停。
// 点击一律走 fireEvent（act 包装同步刷帧——原生 .click() 异步批处理会读不到即时状态）。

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

function renderPage(): void {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const ui: ReactElement = (
    <QueryClientProvider client={client}>
      <ToastHost />
      <AdminMetaPage />
    </QueryClientProvider>
  );
  render(ui);
}

/** 登记字典页签缺省桩（类型清单 + 项清单） */
function stubDicts(): void {
  stub.on("GET", /\/api\/dict-types\?/, () =>
    envelope({ items: [dictType()], page: 1, size: 200, total: 1, totalPages: 1 }),
  );
  stub.on("GET", /\/api\/dict-types\/fault-category\/items/, () => envelope(dictItems()));
}

/** 登记工单类型页签缺省桩（归属表单先登记——更具体路由须排在树清单前不被正则吞掉） */
function stubWoTypes(): void {
  stub.on("GET", /\/api\/wo-types\/[^/]+\/form/, () =>
    envelope({ formKey: "wo-install-form", name: "装机单" }),
  );
  stub.on("GET", /\/api\/wo-types\?/, () => envelope(woTypes()));
}

/** 字典类型名在左清单行与右侧工作区标题各渲染一次 */
async function waitForDictLoaded(): Promise<void> {
  await waitFor(() => {
    expect(screen.getAllByText("故障类别").length).toBeGreaterThan(0);
    expect(screen.getByText("网络类")).toBeTruthy();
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

describe("字典与工单类型管理页", () => {
  it("字典页签加载类型清单并默认渲染 TREE 级联行", async () => {
    stubDicts();
    renderPage();
    await waitForDictLoaded();
    expect(screen.getByRole("tab", { name: "字典管理" })).toBeTruthy();
    expect(screen.getByRole("tab", { name: "工单类型管理" })).toBeTruthy();
    // TREE 递归行（根→子→孙）与级联样例全路径
    expect(screen.getByText("路由器")).toBeTruthy();
    expect(screen.getByText("光猫故障")).toBeTruthy();
    expect(screen.getByText(/级联样例/).textContent).toContain("网络类 / 路由器 / 光猫故障");
  });

  it("新建字典类型弹框提交创建请求（structure FLAT）", async () => {
    stubDicts();
    stub.on("POST", /\/api\/dict-types$/, () => envelope(dictType({ dictKey: "new-dict" })));
    renderPage();
    await waitForDictLoaded();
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
    renderPage();
    await waitForDictLoaded();
    fireEvent.click(screen.getByRole("button", { name: "新建字典" }));
    await screen.findByPlaceholderText("fault-category");
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    expect(screen.getByText("请填写名称")).toBeTruthy();
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });

  it("字典类型停用返回引用清单提示不阻断", async () => {
    stubDicts();
    stub.on("POST", /\/api\/dict-types\/fault-category\/status/, () =>
      envelope({
        dictType: dictType({ status: "DISABLED", versionNo: 4 }),
        references: [{ formKey: "f1", fieldKey: "fault", widget: "select", state: "DRAFT" }],
      }),
    );
    renderPage();
    await waitForDictLoaded();
    // 工作区头部「停用」（DOM 序在项行内停用钮之前）
    fireEvent.click(screen.getAllByRole("button", { name: "停用" })[0]!);
    await waitFor(() => {
      expect(screen.getByRole("status").textContent).toContain("1 处表单字段仍引用该字典");
    });
    const post = stub.calls.find((call) => call.method === "POST" && call.url.includes("/status"));
    expect(post?.body).toMatchObject({ status: "DISABLED", version: 3 });
  });

  it("字典项子树移动弹框：同父提交被前端拦截不发请求", async () => {
    stubDicts();
    renderPage();
    await waitForDictLoaded();
    // 首行（网络类，根项）的「子树移动」
    fireEvent.click(screen.getAllByRole("button", { name: "子树移动" })[0]!);
    expect(await screen.findByText(/子树移动：网络类/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "移动" }));
    expect(screen.getByText("新父项与当前相同")).toBeTruthy();
    expect(stub.calls.some((call) => call.url.includes("/move"))).toBe(false);
  });

  it("切换工单类型页签：三级树渲染与详情面板（含归属表单只读）", async () => {
    stubDicts();
    stubWoTypes();
    renderPage();
    fireEvent.click(screen.getByRole("tab", { name: "工单类型管理" }));
    await waitFor(() => {
      expect(screen.getByText("装机")).toBeTruthy();
    });
    // 树行：编码 · 前缀 mono 段（唯一含 " · " 形态）
    expect(screen.getByText("010200 · JZ")).toBeTruthy();
    // 详情面板（默认选中首节点营帐 010000——树行同码多处，断言至少在详情网格中出现）
    expect(screen.getAllByText("010000").length).toBeGreaterThan(0);
    expect(screen.getByText("一级（分类容器）")).toBeTruthy();
    // 归属表单只读深链
    await waitFor(() => {
      expect(screen.getByText("wo-install-form")).toBeTruthy();
    });
    expect(screen.getByText(/绑定\/换绑唯一入口在表单侧/)).toBeTruthy();
  });

  it("工单类型新建弹框：非法编码被前端拦截（42234 同构预检）", async () => {
    stubDicts();
    stubWoTypes();
    renderPage();
    fireEvent.click(screen.getByRole("tab", { name: "工单类型管理" }));
    await waitFor(() => {
      expect(screen.getByText("装机")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新增类型" }));
    fireEvent.change(await screen.findByPlaceholderText("010200"), { target: { value: "abc" } });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    expect(screen.getByText(/编码形态非法/)).toBeTruthy();
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });

  it("工单类型新建弹框：一级带前缀被拒；合法三级提交带推导父码", async () => {
    stubDicts();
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
    renderPage();
    fireEvent.click(screen.getByRole("tab", { name: "工单类型管理" }));
    await waitFor(() => {
      expect(screen.getByText("装机")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新增类型" }));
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
  });

  it("工单类型行内停用发出 CAS 状态变更", async () => {
    stubDicts();
    stubWoTypes();
    stub.on("POST", /\/api\/wo-types\/010200\/status/, () =>
      envelope({ ...woTypes()[1]!, status: "DISABLED", versionNo: 3 }),
    );
    renderPage();
    fireEvent.click(screen.getByRole("tab", { name: "工单类型管理" }));
    await waitFor(() => {
      expect(screen.getByText("装机")).toBeTruthy();
    });
    // 停用钮序：树行 营帐 → 树行 装机 → 详情面板（选中节点营帐）；[1] = 装机树行
    const stops = screen.getAllByRole("button", { name: "停用" });
    expect(stops.length).toBe(3);
    fireEvent.click(stops[1]!);
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/wo-types/010200/status"));
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ status: "DISABLED", version: 2 });
    });
  });
});
