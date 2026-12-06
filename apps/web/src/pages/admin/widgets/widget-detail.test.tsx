import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { WidgetDetailPage } from "./widget-detail";

// 组件详情页测试（GET /form-widgets/{widgetKey} 详情形态：基本信息 + 引用清单两卡 +
// BUILTIN 只读注记 + configSchema 缺省空态；引用行 formKey 深链表单设计器）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const builtinDetail = {
  id: 1,
  widgetKey: "input",
  name: "单行输入",
  description: "基础单行文本",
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
  configSchema: { properties: { placeholder: { type: "string" } } },
  referenceCount: 0,
  references: [],
};

const customDetail = {
  id: 2,
  widgetKey: "dept-picker",
  name: "部门选择器",
  description: null,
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
  configSchema: null,
  referenceCount: 2,
  references: [
    { formKey: "wo-install-form", formName: "装机单", fieldKey: "dept", state: "DRAFT" },
    { formKey: "alarm-form", formName: null, fieldKey: "owner_org", state: "PUBLISHED" },
  ],
};

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return node;
}

beforeEach(async () => {
  await initLocale();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("组件详情（/admin/widgets/$widgetKey）", () => {
  it("基本信息网格（来源/兼容集/默认位/版本）+ configSchema 渲染 + BUILTIN 只读注记", async () => {
    stub.on("GET", /\/api\/form-widgets\/input$/, () => envelope(builtinDetail));
    renderWithRouter({
      initialPath: "/admin/widgets/input",
      mounts: { "/admin/widgets/$widgetKey": page(<WidgetDetailPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("单行输入")).toBeTruthy();
    });
    expect(screen.getByText("string · text")).toBeTruthy();
    expect(screen.getByText("string")).toBeTruthy(); // 默认位列
    expect(screen.getByText("内置 BUILTIN")).toBeTruthy();
    expect(screen.getByText(/内置组件结构锁定，不可编辑/)).toBeTruthy(); // 只读注记
    // configSchema JSON 展示
    expect(screen.getByText(/placeholder/)).toBeTruthy();
    // 引用面为空 → 引用表单卡不出现
    expect(screen.queryByText(/引用 \d+ 处字段/)).toBeNull();
  });

  it("引用清单（references 面）：行渲染 + formKey 深链导航", async () => {
    stub.on("GET", /\/api\/form-widgets\/dept-picker$/, () => envelope(customDetail));
    const { router } = renderWithRouter({
      initialPath: "/admin/widgets/dept-picker",
      mounts: {
        "/admin/widgets/$widgetKey": page(<WidgetDetailPage />),
        "/design/forms/$formKey": page(<div>designer</div>),
      },
    });
    await waitFor(() => {
      expect(screen.getByText(/引用 2 处字段/)).toBeTruthy();
    });
    expect(screen.getByText("装机单")).toBeTruthy();
    expect(screen.getByText("owner_org")).toBeTruthy();
    expect(screen.getByText("DRAFT")).toBeTruthy();
    // 引用行 formKey 深链 → /design/forms/$formKey
    fireEvent.click(screen.getByRole("button", { name: "装机单" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/forms/wo-install-form");
    });
  });

  it("404 → notFound 空态 + 返回清单入口", async () => {
    stub.on("GET", /\/api\/form-widgets\/ghost$/, () => ({
      status: 404,
      body: { code: 40425, message: "widget not found", traceId: "t" },
    }));
    renderWithRouter({
      initialPath: "/admin/widgets/ghost",
      mounts: { "/admin/widgets/$widgetKey": page(<WidgetDetailPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("目标不存在或已删除")).toBeTruthy();
    });
    // PageHeader backLabel 与空态主操作同名两处
    expect(screen.getAllByRole("button", { name: "返回组件清单" }).length).toBeGreaterThan(0);
  });
});
