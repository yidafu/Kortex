// 流程定义页族组件测试（新增页族批——stubFetch 只桩 fetch 层）。
// 覆盖：清单行渲染 + 状态筛选下推 + 行动作深链；详情页头/版本卡/校验占位（无已发布版本 =
// 只读画布空态说明——bpmn 画布真渲染归 packages/bpmn 测试面）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { ProcessDefinitionsListPage } from "./index";
import { ProcessDesignerPage } from "./$defKey";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const defRow = (defKey: string, name: string, status: string, latestVersion = 0) => ({
  defKey,
  name,
  status,
  source: "CUSTOM",
  latestVersion,
  draftVersionNo: 0,
  updateTime: "2026-11-20T08:30:00Z",
});

let stub: ReturnType<typeof stubFetch>;

describe("流程定义清单页（/design/processes）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("清单行渲染 + 状态筛选下推 + 设计动作深链", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/process-definitions\?/, () =>
      envelope({
        items: [
          defRow("std-approval", "标准审批", "PUBLISHED", 2),
          defRow("e2e-flow-probe", "E2E 流程", "EDITING"),
        ],
        page: 1,
        size: 20,
        total: 2,
        totalPages: 1,
      }),
    );
    const { router } = renderWithRouter({
      initialPath: "/design/processes",
      mounts: {
        "/design/processes": <ProcessDefinitionsListPage />,
        "/design/processes/$defKey": <div data-testid="designer-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("std-approval")).toBeTruthy();
    });
    // E2E 命名空间默认隐藏
    expect(screen.queryByText("e2e-flow-probe")).toBeNull();
    expect(screen.getByText("共 2 个流程定义")).toBeTruthy();
    expect(screen.getByText("v2")).toBeTruthy();
    // 「已发布」呈现于状态 Tag 与筛选 option 两处（状态映射与筛选候选同词表）
    expect(screen.getAllByText("已发布").length).toBeGreaterThan(0);
    // 导入草稿占位（契约无创建端点——禁用 + title 注明）
    const importBtn = screen.getByRole("button", { name: "导入草稿" }) as HTMLButtonElement;
    expect(importBtn.disabled).toBe(true);
    // 状态筛选下推
    fireEvent.change(screen.getByLabelText("状态"), { target: { value: "PUBLISHED" } });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const last = stub.calls
        .filter((c) => c.method === "GET" && c.url.includes("/api/process-definitions"))
        .at(-1);
      expect(last?.url).toContain("status=PUBLISHED");
    });
    // 设计动作深链
    fireEvent.click(screen.getByRole("button", { name: "设计" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/processes/std-approval");
    });
  });

  it("空清单空态", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/process-definitions/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    renderWithRouter({
      initialPath: "/design/processes",
      mounts: { "/design/processes": <ProcessDefinitionsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("暂无流程定义")).toBeTruthy();
    });
  });
});

describe("流程定义详情（/design/processes/$defKey）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("页头 + 版本与发布信息卡 + 无已发布版本画布占位", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/process-definitions\/std-approval$/, () =>
      envelope({
        ...defRow("std-approval", "标准审批", "PUBLISHED", 0),
        latestIrHash: null,
        publishedAt: null,
      }),
    );
    stub.on("GET", /\/api\/process-definitions\/std-approval\/versions/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 0 }),
    );
    const { router } = renderWithRouter({
      initialPath: "/design/processes/std-approval",
      mounts: {
        "/design/processes/$defKey": <ProcessDesignerPage />,
        "/design/processes": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("标准审批")).toBeTruthy();
    });
    expect(screen.getByText("从未发布")).toBeTruthy();
    // 只读画布占位说明（无已发布版本——不拉 bpmn 画布）
    expect(screen.getByText("暂无已发布版本——发布后可在此查看流程图")).toBeTruthy();
    // 校验占位说明
    expect(screen.getByText(/发布后可对最新版本执行发布校验/)).toBeTruthy();
    expect(screen.getByText("暂无发布版本")).toBeTruthy();
    // 返回清单
    fireEvent.click(screen.getByRole("button", { name: "返回流程定义" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/processes");
    });
  });
});
