// 页面骨架件基线（路由布局方案 §5 骨架行为面——语义/角色断言，不断类名；承 ui.test.tsx 口径）。
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Breadcrumbs } from "./breadcrumbs";
import { DataTable } from "./data-table";
import { DetailGrid } from "./detail-grid";
import { FilterBar, FilterField } from "./filter-bar";
import { Input } from "./input";
import { PageHeader } from "./page-header";
import { RouteTabs } from "./route-tabs";
import { SideNav } from "./side-nav";
import { ToolbarRow } from "./toolbar-row";

describe("页面骨架件", () => {
  it("PageHeader——H1 唯一 + 状态徽标/业务键 + 操作与返回", () => {
    const onBack = vi.fn();
    render(
      <PageHeader
        title="工单列表"
        desc="共 1,284 单 · 临期 12"
        status={{ label: "处理中", tone: "primary", dot: true }}
        badge="WO-2026-0001"
        backLabel="返回"
        onBack={onBack}
        actions={<button type="button">发起工单</button>}
      />,
    );
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByText("工单列表")).toBeInTheDocument();
    expect(screen.getByText("处理中")).toBeInTheDocument();
    expect(screen.getByText("WO-2026-0001")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "返回" }));
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("button", { name: "发起工单" })).toBeInTheDocument();
  });

  it("Breadcrumbs——末级纯文本、父级可点", () => {
    const onNavigate = vi.fn();
    render(
      <Breadcrumbs
        items={[
          { label: "系统管理", to: "/admin/dicts" },
          { label: "字典", to: "/admin/dicts" },
          { label: "告警级别" },
        ]}
        onNavigate={onNavigate}
      />,
    );
    const nav = screen.getByRole("navigation", { name: "面包屑" });
    expect(nav).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "系统管理" }));
    expect(onNavigate).toHaveBeenCalledWith("/admin/dicts");
    expect(screen.getByText("告警级别")).toBeInTheDocument();
  });

  it("FilterBar——查询/重置固定行尾", () => {
    const onQuery = vi.fn();
    const onReset = vi.fn();
    render(
      <FilterBar onQuery={onQuery} onReset={onReset}>
        <FilterField label="关键词">
          <Input value="" onChange={() => {}} ariaLabel="关键词" />
        </FilterField>
      </FilterBar>,
    );
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    fireEvent.click(screen.getByRole("button", { name: "重置" }));
    expect(onQuery).toHaveBeenCalledTimes(1);
    expect(onReset).toHaveBeenCalledTimes(1);
  });

  it("DataTable——缺省取值/空值「—」/行点击/操作列", () => {
    const onRowClick = vi.fn();
    interface Row {
      key: string;
      name: string;
      count?: number;
    }
    const rows: Row[] = [
      { key: "a", name: "甲", count: 3 },
      { key: "b", name: "乙" },
    ];
    render(
      <DataTable
        columns={[
          { key: "key", label: "键", mono: true },
          { key: "name", label: "名称" },
          { key: "count", label: "数量", align: "right" },
        ]}
        rows={rows}
        rowKey={(r) => r.key}
        onRowClick={onRowClick}
        rowActions={(r) => (
          <button type="button" onClick={() => onRowClick(r)}>
            查看 {r.key}
          </button>
        )}
      />,
    );
    expect(screen.getByRole("columnheader", { name: "键" })).toBeInTheDocument();
    expect(screen.getByText("甲")).toBeInTheDocument();
    expect(screen.getByText("3")).toBeInTheDocument();
    // 缺省值列：count 缺省 → 「—」
    expect(screen.getByText("—")).toBeInTheDocument();
    fireEvent.click(screen.getByText("乙"));
    expect(onRowClick).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("columnheader", { name: "操作" })).toBeInTheDocument();
  });

  it("DataTable——加载保表头骨架、空态文案", () => {
    const { rerender } = render(
      <DataTable
        columns={[
          { key: "a", label: "列一" },
          { key: "b", label: "列二" },
        ]}
        rows={[]}
        rowKey={(r: { a: string }) => r.a}
        loading
      />,
    );
    expect(screen.getByRole("columnheader", { name: "列一" })).toBeInTheDocument();
    rerender(
      <DataTable
        columns={[
          { key: "a", label: "列一" },
          { key: "b", label: "列二" },
        ]}
        rows={[]}
        rowKey={(r: { a: string }) => r.a}
        empty="没有匹配的表单"
      />,
    );
    expect(screen.getByText("没有匹配的表单")).toBeInTheDocument();
  });

  it("RouteTabs——当前项 aria-selected、点击回传目标", () => {
    const onNavigate = vi.fn();
    render(
      <RouteTabs
        activeKey="overview"
        onNavigate={onNavigate}
        tabs={[
          { key: "overview", label: "概览", to: "/x" },
          { key: "flow", label: "流程轨迹", to: "/x/flow" },
          { key: "locked", label: "版本", to: "/x/versions", disabled: true },
        ]}
      />,
    );
    expect(screen.getByRole("tab", { name: "概览" })).toHaveAttribute("aria-selected", "true");
    fireEvent.click(screen.getByRole("tab", { name: "流程轨迹" }));
    expect(onNavigate).toHaveBeenCalledWith("/x/flow");
    const locked = screen.getByRole("tab", { name: "版本" });
    expect(locked).toBeDisabled();
    fireEvent.click(locked);
    expect(onNavigate).toHaveBeenCalledTimes(1);
  });

  it("DetailGrid——无右栏不渲染栅格", () => {
    const { container, rerender } = render(<DetailGrid>主内容</DetailGrid>);
    expect(container.textContent).toBe("主内容");
    rerender(
      <DetailGrid rail={<div>右栏</div>}>
        <div>主内容</div>
      </DetailGrid>,
    );
    expect(screen.getByText("右栏")).toBeInTheDocument();
  });

  it("ToolbarRow——左右两槽", () => {
    render(
      <ToolbarRow
        left={<button type="button">全部</button>}
        right={<button type="button">导出</button>}
      />,
    );
    expect(screen.getByRole("button", { name: "全部" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "导出" })).toBeInTheDocument();
  });

  it("SideNav——分组高亮 + 徽标 + 禁用项保留文案", () => {
    const onNavigate = vi.fn();
    render(
      <SideNav
        activeKey="admin.org.people"
        onNavigate={onNavigate}
        groups={[
          {
            key: "g1",
            label: "组织与人员",
            items: [
              { key: "admin.org.units", label: "组织架构", to: "/admin/org/units" },
              { key: "admin.org.people", label: "人员", to: "/admin/org/people" },
              { key: "admin.org.proxies", label: "代理", to: "/admin/org/proxies" },
            ],
          },
          {
            key: "g2",
            label: "待落页",
            items: [
              {
                key: "admin.intake.credentials",
                label: "接入凭证",
                disabled: true,
                disabledReason: "下批落页",
              },
            ],
          },
        ]}
      />,
    );
    const nav = screen.getByRole("navigation", { name: "分区导航" });
    expect(nav).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "组织架构" }));
    expect(onNavigate).toHaveBeenCalledWith("/admin/org/units");
    const people = screen.getByRole("button", { name: "人员" });
    expect(people).toHaveAttribute("aria-current", "page");
    const disabled = screen.getByRole("button", { name: "接入凭证" });
    expect(disabled).toBeDisabled();
  });

  it("SideNav——计数角标 99+ 封顶", () => {
    render(
      <SideNav
        onNavigate={() => {}}
        groups={[
          {
            key: "g",
            label: "工单",
            items: [{ key: "w.todos", label: "我的待办", to: "/workbench/todos", badge: 128 }],
          },
        ]}
      />,
    );
    expect(screen.getByText("99+")).toBeInTheDocument();
  });
});
