// 表单清单页组件测试（本页此前无组件测试——随 Pagination 接入批补齐分页交互最小面：
// stubFetch 只桩 fetch 层，表单设计器核心设计 §2-6 口径；覆盖行渲染 + 服务端分页翻页重查）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { FormsListPage } from "./index";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const formRow = (formKey: string, name: string, status: string) => ({
  formKey,
  name,
  status,
  currentVersion: 1,
  woTypeCode: null,
  updateTime: "2026-11-14T10:00:00Z",
});

let stub: ReturnType<typeof stubFetch>;

describe("表单清单页（/design/forms）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("服务端分页：总数自 Page 载体渲染 + 翻页触发带 page=2 的第二次请求", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms/, (url) => {
      const page = Number(new URL(url).searchParams.get("page") ?? "1");
      return envelope({
        items:
          page === 1
            ? [formRow("device-change", "设备异动", "PUBLISHED")]
            : [formRow("alarm-handle", "告警处置", "DRAFT")],
        page,
        size: 20,
        total: 21,
        totalPages: 2,
      });
    });
    renderWithRouter({
      initialPath: "/design/forms",
      mounts: { "/design/forms": <FormsListPage /> },
    });
    await waitFor(() => {
      expect(screen.getByText("device-change")).toBeTruthy();
    });
    // total 自响应 Page 载体带出渲染（21 > 当前页 items.length）
    expect(screen.getByText("共 21 条")).toBeTruthy();
    expect(screen.queryByText("alarm-handle")).toBeNull();
    // 翻页 = setState → queryKey 变化 → 真实 refetch（第二次请求带 page=2）
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("alarm-handle")).toBeTruthy();
    });
    const page2Call = stub.calls
      .filter((c) => c.method === "GET" && c.url.includes("/api/forms?"))
      .at(-1);
    expect(page2Call?.url).toContain("page=2");
  });
});
