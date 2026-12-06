import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { TemplateEditorPage } from "./template-editor-page";
import { TemplatesListPage } from "./templates-page";
import { ensureMessagesStrings } from "./strings";

// 模板页族测试（清单 + 编辑器 + test-send）。覆盖：清单渲染（版本/状态两态）、新建 POST 载荷
// （templateKey 必携 + 版本自动递增不开放指定）、编辑器回显、PUBLISHED 不可编辑（保存禁用——
// 40971 口径前端锁）、发布 POST、test-send 载荷（样例上下文 JSON）与结果回显（宽松预览 +
// errorCode 诊断）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const template = (overrides: Record<string, unknown> = {}) => ({
  templateKey: "tpl-urge",
  version: 3,
  channelKey: "in-site",
  title: "工单催办：{{businessKey}}",
  body: "您好，{{businessKey}} 已催办 {{times}} 次，请及时处理。",
  status: "DRAFT",
  createTime: null,
  updateTime: null,
  ...overrides,
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return node;
}

beforeEach(async () => {
  await initLocale();
  ensureMessagesStrings();
  clearToasts();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
  clearToasts();
});

describe("模板清单（/messages/templates）", () => {
  it("清单渲染（版本/渠道/状态两态）", async () => {
    stub.on("GET", /\/api\/message\/templates(\?|$)/, () =>
      envelope({
        items: [
          template(),
          template({
            templateKey: "tpl-overdue",
            title: "工单超时：{{businessKey}}",
            status: "PUBLISHED",
            version: 1,
          }),
        ],
        total: 2,
      }),
    );
    renderWithRouter({
      initialPath: "/admin/messages/templates",
      mounts: { "/admin/messages/templates": page(<TemplatesListPage />) },
    });
    await waitFor(() => {
      expect(screen.getByText("tpl-urge")).toBeTruthy();
    });
    expect(screen.getByText("tpl-overdue")).toBeTruthy();
    expect(screen.getByText("v3")).toBeTruthy();
    expect(screen.getByText("工单催办：{{businessKey}}")).toBeTruthy();
    expect(screen.getByText("已发布 PUBLISHED")).toBeTruthy();
    expect(screen.getAllByText("草稿 DRAFT").length).toBeGreaterThan(0);
  });

  it("新建模板：POST 载荷（templateKey 必携）", async () => {
    stub.on("GET", /\/api\/message\/templates(\?|$)/, () => envelope({ items: [], total: 0 }));
    stub.on("POST", /\/api\/message\/templates$/, () => envelope(template()));
    renderWithRouter({
      initialPath: "/admin/messages/templates",
      mounts: { "/admin/messages/templates": page(<TemplatesListPage />) },
    });
    fireEvent.click(await screen.findByRole("button", { name: "新建模板" }));
    fireEvent.change(screen.getByRole("textbox", { name: "templateKey" }), {
      target: { value: "tpl-new" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.endsWith("/templates"),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ templateKey: "tpl-new", channelKey: "" });
    });
  });
});

describe("模板编辑器（/messages/templates/$templateKey）", () => {
  function renderEditor(overrides: Record<string, unknown> = {}) {
    stub.on("GET", /\/api\/message\/templates\/tpl-urge$/, () => envelope(template(overrides)));
    return renderWithRouter({
      initialPath: "/admin/messages/templates/tpl-urge",
      mounts: {
        "/admin/messages/templates/$templateKey": page(<TemplateEditorPage />),
      },
    });
  }

  it("DRAFT 回显 + 编辑保存 PUT 载荷", async () => {
    renderEditor();
    await waitFor(() => {
      expect(
        (screen.getByRole("textbox", { name: "标题（{{key}} 占位渲染）" }) as HTMLInputElement)
          .value,
      ).toContain("{{businessKey}}");
    });
    stub.on("PUT", /\/api\/message\/templates\/tpl-urge$/, () => envelope(template()));
    fireEvent.change(screen.getByRole("textbox", { name: "标题（{{key}} 占位渲染）" }), {
      target: { value: "改题：{{businessKey}}" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find((call) => call.method === "PUT");
      expect(put?.body).toMatchObject({
        templateKey: "tpl-urge",
        channelKey: "in-site",
        title: "改题：{{businessKey}}",
      });
    });
  });

  it("PUBLISHED 不可编辑（保存/发布禁用——40971 前端锁）", async () => {
    renderEditor({ status: "PUBLISHED" });
    await waitFor(() => {
      expect(screen.getByText("已发布 PUBLISHED")).toBeTruthy();
    });
    expect(screen.getByRole("button", { name: "保存" }).hasAttribute("disabled")).toBe(true);
    expect(screen.getByRole("button", { name: "发布" }).hasAttribute("disabled")).toBe(true);
    expect(stub.calls.some((call) => call.method === "PUT")).toBe(false);
  });

  it("发布 POST（版本冻结回显）", async () => {
    renderEditor();
    await waitFor(() => {
      expect(screen.getByRole("textbox", { name: "标题（{{key}} 占位渲染）" })).toBeTruthy();
    });
    stub.on("POST", /\/api\/message\/templates\/tpl-urge\/publish$/, () =>
      envelope(template({ status: "PUBLISHED" })),
    );
    fireEvent.click(screen.getByRole("button", { name: "发布" }));
    await waitFor(() => {
      expect(
        stub.calls.some((call) => call.method === "POST" && call.url.includes("/publish")),
      ).toBe(true);
      expect(screen.getByText(/模板已发布 v3/)).toBeTruthy();
    });
  });

  it("test-send：载荷（样例上下文 JSON + 接收人）+ 结果回显（宽松预览）", async () => {
    renderEditor();
    await waitFor(() => {
      expect(screen.getByRole("textbox", { name: "标题（{{key}} 占位渲染）" })).toBeTruthy();
    });
    stub.on("POST", /\/api\/message\/templates\/tpl-urge\/test-send$/, () =>
      envelope({
        success: true,
        channelKey: "in-site",
        title: "工单催办：SBWX001",
        body: "您好，SBWX001 已催办 {{unknownKey}} 次，请及时处理。",
        errorCode: null,
      }),
    );
    fireEvent.click(screen.getByRole("button", { name: "测试发送" }));
    fireEvent.change(screen.getByRole("textbox", { name: "接收人人员键（username）" }), {
      target: { value: "wang-wei" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "样例上下文（JSON 键值）" }), {
      target: { value: '{"businessKey":"SBWX001"}' },
    });
    fireEvent.click(screen.getByRole("button", { name: "发送" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/test-send"));
      expect(post?.body).toEqual({
        recipientId: "wang-wei",
        sampleContext: { businessKey: "SBWX001" },
      });
      expect(screen.getByText(/投递成功/)).toBeTruthy();
      expect((screen.getByRole("textbox", { name: "标题产物" }) as HTMLInputElement).value).toBe(
        "工单催办：SBWX001",
      );
      // 宽松渲染：未知键保留原样可排查
      expect(
        (screen.getByRole("textbox", { name: "正文产物" }) as HTMLTextAreaElement).value,
      ).toContain("{{unknownKey}}");
    });
  });

  it("test-send 非法 JSON → 前端预检（不发请求）", async () => {
    renderEditor();
    await waitFor(() => {
      expect(screen.getByRole("textbox", { name: "标题（{{key}} 占位渲染）" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "测试发送" }));
    fireEvent.change(screen.getByRole("textbox", { name: "样例上下文（JSON 键值）" }), {
      target: { value: "{bad json" },
    });
    fireEvent.click(screen.getByRole("button", { name: "发送" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("JSON");
    });
    expect(stub.calls.some((call) => call.url.includes("/test-send"))).toBe(false);
  });
});
