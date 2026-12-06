// 路由壳冒烟（路由布局方案 M1——根路由 notFound + AppShell 分区切换钮；占位首页已删，
// 登录默认落页 = /workbench/orders 重定向，§10-3）。
import { initLocale } from "@kortex/i18n";
import { render, screen } from "@testing-library/react";
import { beforeAll, describe, expect, it } from "vitest";
import { AppShell } from "../components/app-shell";
import { NotFoundView } from "../routes";
import { renderWithRouter } from "./render-with-router";

describe("路由壳冒烟", () => {
  beforeAll(async () => {
    await initLocale();
  });

  it("NotFound 视图渲染提示与返回动作", () => {
    render(<NotFoundView />);
    expect(screen.getByText(/页面不存在/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "返回工单列表" })).toBeInTheDocument();
  });

  it("AppShell 渲染三分区切换钮", async () => {
    // RouterProvider 首帧异步装配（app-shell.test 同口径）——用 findBy 等待装配完成
    renderWithRouter({
      initialPath: "/",
      mounts: {
        "/": (
          <AppShell>
            <div>内容</div>
          </AppShell>
        ),
      },
    });
    expect(await screen.findByRole("navigation", { name: "全局分区" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "工作台" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "设计中心" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "系统管理" })).toBeInTheDocument();
  });
});
