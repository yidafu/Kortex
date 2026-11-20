import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { FormWidgetsAdminPage } from "./index";

// 组件注册表管理页测试（stubFetch 信封形桩 + renderWithRouter 内存路由——
// 只桩 fetch 层消费契约，写端点后端实现由并行代理落码，本页不依赖真后端）。
// 覆盖：清单列渲染 + BUILTIN 编辑禁用态、过滤参数透传（source/keyword）、
// 服务端分页翻页真实请求、注册 POST 载荷（封闭集 dataTypes + 默认位 + 幂等头 +
// 无 source 字段）、编辑 PUT（CAS version）、停用 40921 错误信封 toast 回显、
// 引用详情展开行（引用清单 + formKey 深链）。
// 点击一律走 fireEvent（act 包装同步刷帧——原生 .click() 异步批处理会读不到即时状态）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

/** 清单行 fixture（FormWidget 线格式——BUILTIN / CUSTOM 各一） */
const builtinWidget = {
  id: 1,
  widgetKey: "input",
  name: "单行输入",
  description: null,
  icon: null,
  category: "基础控件",
  sortNo: 1,
  dataTypes: ["string", "text"],
  defaultFor: ["string"],
  dictStructure: null,
  renderer: null,
  source: "BUILTIN",
  pluginId: null,
  status: "ENABLED",
  versionNo: 1,
};

const customWidget = {
  id: 2,
  widgetKey: "dept-picker",
  name: "部门选择器",
  description: null,
  icon: null,
  category: "选择控件",
  sortNo: 2,
  dataTypes: ["org"],
  defaultFor: ["org"],
  dictStructure: null,
  renderer: null,
  source: "CUSTOM",
  pluginId: null,
  status: "ENABLED",
  versionNo: 2,
};

/** 详情 fixture（FormWidgetDetail——config_schema + 引用清单面） */
const widgetDetail = () => ({
  ...customWidget,
  configSchema: null,
  referenceCount: 2,
  references: [
    { formKey: "wo-install-form", formName: "装机单", fieldKey: "dept", state: "DRAFT" },
    { formKey: "alarm-form", formName: null, fieldKey: "owner_org", state: "PUBLISHED" },
  ],
});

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

function renderPage(initialPath = "/admin/form-widgets") {
  return renderWithRouter({
    initialPath,
    mounts: { "/admin/form-widgets": page(<FormWidgetsAdminPage />) },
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

describe("组件注册表清单（/admin/form-widgets）", () => {
  it("清单列渲染（typeKey/名称/来源/类别/dataType/默认位/状态）+ BUILTIN 编辑禁用态", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({
        items: [builtinWidget, customWidget],
        page: 1,
        size: 20,
        total: 2,
        totalPages: 1,
      }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("单行输入")).toBeTruthy();
    });
    expect(screen.getByText("input")).toBeTruthy();
    expect(screen.getByText("dept-picker")).toBeTruthy();
    expect(screen.getByText("基础控件")).toBeTruthy();
    expect(screen.getByText("string · text")).toBeTruthy();
    expect(screen.getByText("string")).toBeTruthy();
    // 默认位徽标（名称旁 Tag + 默认位列值）
    expect(screen.getAllByText("默认").length).toBeGreaterThan(0);
    // BUILTIN 编辑钮禁用 + tooltip（span title 承载——Button 不透传 title）
    const disabledSlot = screen.getByTitle("内置组件结构锁定，不可编辑");
    const disabledBtn = within(disabledSlot).getByRole("button", { name: "编辑" });
    expect((disabledBtn as HTMLButtonElement).disabled).toBe(true);
    // CUSTOM 行编辑钮可用
    const customRow = screen.getByText("dept-picker").closest("tr")!;
    expect(
      (within(customRow).getByRole("button", { name: "编辑" }) as HTMLButtonElement).disabled,
    ).toBe(false);
  });

  it("过滤参数透传：来源/关键词变更触发带 source=/keyword= 的真实请求", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("暂无组件条目")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("combobox", { name: "来源" }), {
      target: { value: "CUSTOM" },
    });
    await waitFor(() => {
      const last = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/form-widgets?"))
        .at(-1);
      expect(last?.url).toContain("source=CUSTOM");
    });
    fireEvent.change(screen.getByRole("textbox", { name: "关键词" }), {
      target: { value: "dept" },
    });
    await waitFor(() => {
      const last = stub.calls
        .filter((call) => call.method === "GET" && call.url.includes("/api/form-widgets?"))
        .at(-1);
      expect(last?.url).toContain("source=CUSTOM");
      expect(last?.url).toContain("keyword=dept");
    });
    // 空串过滤不透传键（状态缺省未发 status=）
    expect(stub.calls.some((call) => call.url.includes("status="))).toBe(false);
  });

  it("服务端分页：总数自 Page 载体渲染 + 翻页触发带 page=2 的第二次真实请求", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, (url) => {
      const pageNum = Number(new URL(url).searchParams.get("page") ?? "1");
      const rows =
        pageNum === 1
          ? [builtinWidget]
          : [{ ...customWidget, id: 3, widgetKey: "org-select", name: "机构选择" }];
      return envelope({ items: rows, page: pageNum, size: 20, total: 21, totalPages: 2 });
    });
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("单行输入")).toBeTruthy();
    });
    expect(screen.getByText("共 21 条")).toBeTruthy();
    expect(screen.queryByText("机构选择")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("机构选择")).toBeTruthy();
    });
    const page2Call = stub.calls
      .filter((call) => call.method === "GET" && call.url.includes("/api/form-widgets?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
  });
});

describe("注册组件（POST /form-widgets）", () => {
  it("提交载荷断言：封闭集 dataTypes + 默认位 + 幂等头 + 无 source 字段（来源服务端固定）", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({ items: [builtinWidget], page: 1, size: 20, total: 1, totalPages: 1 }),
    );
    stub.on("POST", /\/api\/form-widgets$/, () =>
      envelope({ ...customWidget, widgetKey: "rich_text", name: "富文本输入", source: "CUSTOM" }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("单行输入")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "注册组件" }));
    fireEvent.change(await screen.findByPlaceholderText("rich_text"), {
      target: { value: "rich_text" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "富文本输入" },
    });
    // 封闭集 checkbox 组（词表 = form-runtime DATA_TYPES，展示文案 = dataTypeLabel）
    fireEvent.click(screen.getByLabelText("单行文本"));
    fireEvent.click(screen.getByLabelText("多行文本"));
    fireEvent.click(screen.getByLabelText("单行文本 · 默认"));
    fireEvent.click(screen.getByRole("button", { name: "注册" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/form-widgets$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        widgetKey: "rich_text",
        name: "富文本输入",
        dataTypes: ["string", "text"],
        defaultFor: ["string"],
      });
      // 契约裁定：source 服务端固定 CUSTOM——请求体不含该字段
      expect(post?.body && typeof post.body === "object" && "source" in post.body).toBe(false);
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
    // 成功后弹框关闭 + toast
    await waitFor(() => {
      expect(screen.getByRole("status").textContent).toContain("组件已注册");
    });
  });

  it("typeKey 非法形态被前端拦截不发请求", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("暂无组件条目")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "注册组件" }));
    fireEvent.change(await screen.findByPlaceholderText("rich_text"), {
      target: { value: "1Bad-Key" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "非法键" },
    });
    fireEvent.click(screen.getByLabelText("单行文本"));
    fireEvent.click(screen.getByRole("button", { name: "注册" }));
    // TanStack Form handleSubmit 内部微任务后置 — 错误回显走 findByText 轮询
    await screen.findByText(/typeKey 形态非法/);
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });
});

describe("编辑组件（PUT /form-widgets/{widgetKey}）", () => {
  it("CUSTOM 行编辑：表单预填 + 保存 PUT 载荷（name/dataTypes/version CAS）", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({
        items: [builtinWidget, customWidget],
        page: 1,
        size: 20,
        total: 2,
        totalPages: 1,
      }),
    );
    stub.on("PUT", /\/api\/form-widgets\/dept-picker$/, () =>
      envelope({ ...widgetDetail(), name: "部门选择器 Pro", versionNo: 3 }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dept-picker")).toBeTruthy();
    });
    const customRow = screen.getByText("dept-picker").closest("tr")!;
    fireEvent.click(within(customRow).getByRole("button", { name: "编辑" }));
    await waitFor(() => {
      expect(screen.getByText(/编辑组件：dept-picker/)).toBeTruthy();
    });
    const nameInput = screen.getByRole("textbox", { name: "名称" }) as HTMLInputElement;
    expect(nameInput.value).toBe("部门选择器");
    fireEvent.change(nameInput, { target: { value: "部门选择器 Pro" } });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && /\/api\/form-widgets\/dept-picker$/.test(call.url),
      );
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({
        name: "部门选择器 Pro",
        category: "选择控件",
        sortNo: 2,
        dataTypes: ["org"],
        defaultFor: ["org"],
        version: 2,
      });
    });
    await waitFor(() => {
      expect(screen.getByRole("status").textContent).toContain("组件已保存");
    });
  });
});

describe("启停与 40921 错误信封（POST /form-widgets/{widgetKey}/status）", () => {
  it("停用被 40921 拒绝：POST 载荷 CAS + 错误信封 code 回显 toast", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({
        items: [builtinWidget, customWidget],
        page: 1,
        size: 20,
        total: 2,
        totalPages: 1,
      }),
    );
    stub.on("POST", /\/api\/form-widgets\/dept-picker\/status$/, () => ({
      status: 409,
      body: { code: 40921, message: "默认组件不可停用", traceId: "test" },
    }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dept-picker")).toBeTruthy();
    });
    const customRow = screen.getByText("dept-picker").closest("tr")!;
    fireEvent.click(within(customRow).getByRole("button", { name: "停用" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/form-widgets/dept-picker/status"),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ status: "DISABLED", version: 2 });
      // 错误信封回显：toast 文案含业务码 40921（role=status）
      expect(screen.getByRole("status").textContent).toContain("40921");
    });
  });

  it("启用成功：响应 detail 回填 + 成功 toast", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({
        items: [{ ...customWidget, status: "DISABLED" }],
        page: 1,
        size: 20,
        total: 1,
        totalPages: 1,
      }),
    );
    stub.on("POST", /\/api\/form-widgets\/dept-picker\/status$/, () =>
      envelope({ ...customWidget, status: "ENABLED", versionNo: 3 }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dept-picker")).toBeTruthy();
    });
    const row = screen.getByText("dept-picker").closest("tr")!;
    fireEvent.click(within(row).getByRole("button", { name: "启用" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/form-widgets/dept-picker/status"),
      );
      expect(post?.body).toMatchObject({ status: "ENABLED", version: 2 });
      expect(screen.getByRole("status").textContent).toContain("启用成功");
    });
  });
});

describe("引用详情（GET /form-widgets/{widgetKey} references 面）", () => {
  it("展开行渲染引用清单（表单/字段/状态 + formKey 深链）", async () => {
    stub.on("GET", /\/api\/form-widgets\?/, () =>
      envelope({
        items: [builtinWidget, customWidget],
        page: 1,
        size: 20,
        total: 2,
        totalPages: 1,
      }),
    );
    stub.on("GET", /\/api\/form-widgets\/dept-picker$/, () => envelope(widgetDetail()));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText("dept-picker")).toBeTruthy();
    });
    const customRow = screen.getByText("dept-picker").closest("tr")!;
    fireEvent.click(within(customRow).getByRole("button", { name: "引用详情" }));
    // detail 请求真实发生 + 展开行渲染引用清单
    await waitFor(() => {
      expect(
        stub.calls.some(
          (call) => call.method === "GET" && /\/api\/form-widgets\/dept-picker$/.test(call.url),
        ),
      ).toBe(true);
      expect(screen.getByText(/引用清单 · dept-picker/)).toBeTruthy();
    });
    expect(screen.getByText(/引用 2 处字段/)).toBeTruthy();
    expect(screen.getByText("装机单")).toBeTruthy();
    expect(screen.getByText("dept")).toBeTruthy();
    expect(screen.getByText("DRAFT")).toBeTruthy();
    expect(screen.getByText("owner_org")).toBeTruthy();
    // 深链目标（title 承载 /design/forms/<formKey>；点击导航不进组件测试断言）
    expect(screen.getByTitle("/design/forms/wo-install-form")).toBeTruthy();
    // 无名表单回退显示 formKey
    expect(screen.getByText("alarm-form")).toBeTruthy();
  });
});
