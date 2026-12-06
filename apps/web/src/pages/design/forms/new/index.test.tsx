// 新建表单页组件测试（弹框升页批——stubFetch 只桩 fetch 层；覆盖 kebab-case 预检 / POST 载荷 /
// 成功跳设计器 / 空必填禁用）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../test/render-with-router";
import { FormsCreatePage } from "./index";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

let stub: ReturnType<typeof stubFetch>;

describe("新建表单页（/design/forms/new）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("非法表单键：inline 校验呈现 + 不发请求；合法值修复后可提交", async () => {
    await initLocale();
    stub = stubFetch();
    let created = false;
    stub.on("POST", /\/api\/forms$/, () => {
      created = true;
      return envelope({ formKey: "device-change", name: "设备异动申请" });
    });
    renderWithRouter({
      initialPath: "/design/forms/new",
      mounts: {
        "/design/forms/new": <FormsCreatePage />,
        "/design/forms/$formKey": <div data-testid="designer-dest" />,
      },
    });
    // RouterProvider 首挂载异步完成路由匹配——先等页面框架就绪再交互
    const keyInput = await screen.findByLabelText("表单键");
    fireEvent.change(keyInput, { target: { value: "Bad_Key" } });
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "设备异动申请" } });
    // 非法形态 → 错误行内说明 + 提交禁用
    await waitFor(() => {
      expect(screen.getByRole("alert")).toBeTruthy();
    });
    const save = screen.getByRole("button", { name: "保存" }) as HTMLButtonElement;
    expect(save.disabled).toBe(true);
    fireEvent.click(save);
    expect(created).toBe(false);
    // 修复 → 可提交
    fireEvent.change(keyInput, { target: { value: "device-change" } });
    await waitFor(() => {
      expect((screen.getByRole("button", { name: "保存" }) as HTMLButtonElement).disabled).toBe(
        false,
      );
    });
  });

  it("提交 POST /forms 载荷（Idempotency-Key 头）+ 成功跳设计器", async () => {
    await initLocale();
    stub = stubFetch();
    let created = false;
    stub.on("POST", /\/api\/forms$/, () => {
      created = true;
      return envelope({ formKey: "device-change", name: "设备异动申请" });
    });
    const { router } = renderWithRouter({
      initialPath: "/design/forms/new",
      mounts: {
        "/design/forms/new": <FormsCreatePage />,
        "/design/forms/$formKey": <div data-testid="designer-dest" />,
      },
    });
    // RouterProvider 首挂载异步完成路由匹配——先等页面框架就绪再交互
    fireEvent.change(await screen.findByLabelText("表单键"), {
      target: { value: "device-change" },
    });
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "设备异动申请" } });
    fireEvent.change(screen.getByLabelText("描述"), { target: { value: "配变异动申请单" } });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      expect(created).toBe(true);
    });
    // openapi-fetch 0.17 经 Request 对象调 fetch——载荷断言走 stub.calls 记录（C8 实证口径）
    const post = stub.calls.find((c) => c.method === "POST" && c.url.endsWith("/api/forms"));
    expect(post?.body).toEqual({
      formKey: "device-change",
      name: "设备异动申请",
      description: "配变异动申请单",
    });
    expect(post?.headers["idempotency-key"]).toBeTruthy();
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/forms/device-change");
    });
  });

  it("必填缺失：保存禁用；取消返回清单", async () => {
    await initLocale();
    stub = stubFetch();
    const { router } = renderWithRouter({
      initialPath: "/design/forms/new",
      mounts: {
        "/design/forms/new": <FormsCreatePage />,
        "/design/forms": <div data-testid="list-dest" />,
      },
    });
    await waitFor(() => {
      expect(screen.getByLabelText("表单键")).toBeTruthy();
    });
    expect((screen.getByRole("button", { name: "保存" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/forms");
    });
  });
});
