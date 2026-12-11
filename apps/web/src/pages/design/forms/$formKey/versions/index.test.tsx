// 版本与快照页组件测试（抽屉升页批——stubFetch 只桩 fetch 层；覆盖版本列表渲染 / 快照装载 /
// diff 入口存在；快照不可变语义呈现）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../../test/render-with-router";
import { FormVersionsPage } from "./index";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

let stub: ReturnType<typeof stubFetch>;

describe("版本与快照页（/design/forms/$formKey/versions）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("版本列表渲染 + 点版本行装载快照 + 对比入口", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms\/device-change\/versions$/, () =>
      envelope([
        { version: 2, publishedAt: "2026-11-14T10:00:00Z", publishedBy: "dev-user" },
        { version: 1, publishedAt: "2026-11-12T09:00:00Z", publishedBy: "dev-user" },
      ]),
    );
    let snapshotLoaded = false;
    stub.on("GET", /\/api\/forms\/device-change\/versions\/2$/, () => {
      snapshotLoaded = true;
      return envelope({ formKey: "device-change", version: 2, schema: {} });
    });
    renderWithRouter({
      initialPath: "/design/forms/device-change/versions",
      mounts: {
        "/design/forms/$formKey/versions": <FormVersionsPage />,
        "/design/forms/$formKey": <div data-testid="designer-dest" />,
      },
    });
    // 版本行渲染（发布时间本地化）
    await waitFor(() => {
      expect(screen.getByText("v2")).toBeTruthy();
    });
    expect(screen.getByText("2026-11-14 10:00")).toBeTruthy();
    expect(screen.getByText("v1")).toBeTruthy();
    // 缺省快照位提示
    expect(screen.getByText(/选择版本查看快照/)).toBeTruthy();
    // 点版本行 → 快照 GET + JSON 呈现
    fireEvent.click(screen.getByText("v2"));
    await waitFor(() => {
      expect(snapshotLoaded).toBe(true);
    });
    await waitFor(() => {
      expect(screen.getByText(/"version": 2/)).toBeTruthy();
    });
    // 对比上一版入口在页头操作区（选中后可用）
    const diff = screen.getByRole("button", { name: "对比上一版" }) as HTMLButtonElement;
    expect(diff.disabled).toBe(false);
    // 返回设计器入口
    fireEvent.click(screen.getByRole("button", { name: "返回设计器" }));
    await waitFor(() => {
      expect(screen.getByTestId("designer-dest")).toBeTruthy();
    });
  });

  it("无发布版本空态", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms\/fresh-form\/versions$/, () => envelope([]));
    renderWithRouter({
      initialPath: "/design/forms/fresh-form/versions",
      mounts: {
        "/design/forms/$formKey/versions": <FormVersionsPage />,
        "/design/forms/$formKey": <div data-testid="designer-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("尚无发布版本")).toBeTruthy();
    });
    const diff = screen.getByRole("button", { name: "对比上一版" }) as HTMLButtonElement;
    expect(diff.disabled).toBe(true);
  });

  it("结构化 diff：字段级条目 + 属性级 before → after，不再回显整段 JSON", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms\/device-change\/versions$/, () =>
      envelope([
        { version: 2, publishedAt: "2026-11-14T10:00:00Z", publishedBy: "dev-user" },
        { version: 1, publishedAt: "2026-11-12T09:00:00Z", publishedBy: "dev-user" },
      ]),
    );
    stub.on("GET", /\/api\/forms\/device-change\/versions\/2$/, () =>
      envelope({ formKey: "device-change", version: 2 }),
    );
    stub.on("GET", /\/api\/forms\/device-change\/versions\/diff/, () =>
      envelope({
        entries: [
          {
            path: "title",
            change: "MODIFIED",
            label: "报修标题",
            parentFieldKey: null,
            changes: [{ property: "label", before: "旧标题", after: "新标题" }],
          },
          { path: "removed", change: "REMOVED", label: "旧字段" },
          { path: "added", change: "ADDED", label: "新字段", parentFieldKey: "items" },
        ],
      }),
    );
    renderWithRouter({
      initialPath: "/design/forms/device-change/versions",
      mounts: {
        "/design/forms/$formKey/versions": <FormVersionsPage />,
        "/design/forms/$formKey": <div data-testid="designer-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("v2")).toBeTruthy();
    });
    fireEvent.click(screen.getByText("v2"));
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "对比上一版" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "对比上一版" }));
    await waitFor(() => {
      expect(screen.getByText("报修标题")).toBeTruthy();
    });
    expect(screen.getByText("修改")).toBeTruthy();
    expect(screen.getByText("移除")).toBeTruthy();
    expect(screen.getByText("新增")).toBeTruthy();
    expect(screen.getByText(/旧标题 → 新标题/)).toBeTruthy();
    expect(screen.getByText(/父：items/)).toBeTruthy();
    expect(screen.queryByText(/"entries"/)).toBeNull();
  });
});
