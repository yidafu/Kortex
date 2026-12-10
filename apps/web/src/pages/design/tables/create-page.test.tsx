// 新建表页宿主侧测试（路由 / 适配器线格式 / 未保存离开拦截）：
// 表单内部交互见 @kortex/table-designer 的 create-table-form.test.tsx；
// 本文件只钉「组件 + 端口适配 + 路由」的接线（stubFetch 只桩 fetch 层）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { TableCreatePage } from "./create-page";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const tableEntry = (name: string) => ({
  tableName: name,
  displayName: name,
  status: "ACTIVE",
  role: "MAIN",
  platform: false,
  currentStructureVersion: 0,
  ownerFormKey: null,
  driftStatus: "NOT_CHECKED",
  pendingPlanNo: null,
});

const tableDef = (name: string) => ({
  tableName: name,
  status: "ACTIVE",
  role: "MAIN",
  currentStructureVersion: 1,
  driftStatus: "CONSISTENT",
  columns: [],
  indexes: [],
  version: 0,
});

let stub: ReturnType<typeof stubFetch>;

/** 表名占用预检的注册中心清单（GET /tables?page=1&size=200） */
const stubRegistry = (names: string[]): void => {
  stub.on("GET", /\/api\/tables\?/, () =>
    envelope({
      items: names.map(tableEntry),
      page: 1,
      size: 200,
      total: names.length,
      totalPages: 1,
    }),
  );
};

const mountCreate = () =>
  renderWithRouter({
    initialPath: "/design/tables/new",
    mounts: {
      "/design/tables/new": (
        <>
          <TableCreatePage />
          <ToastHost />
        </>
      ),
      "/design/tables/$tableKey": (
        <>
          <div data-testid="modeling-dest" />
          <ToastHost />
        </>
      ),
      "/design/tables": <div data-testid="list-dest" />,
    },
  });

const postCalls = () =>
  stub.calls.filter((c) => c.method === "POST" && c.url.endsWith("/api/tables"));

describe("新建表页宿主接线（TableCreatePage）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("页头 + 表单挂载 + 表名占用清单预检（GET page=1&size=200）", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    mountCreate();
    expect(await screen.findAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("heading", { level: 1 })?.textContent).toBe("新建表");
    expect(await screen.findByLabelText("表组角色")).toBeTruthy();
    await waitFor(() => {
      const call = stub.calls.find((c) => c.method === "GET" && c.url.includes("/api/tables?"));
      expect(call?.url).toContain("page=1");
      expect(call?.url).toContain("size=200");
    });
  });

  it("创建成功：POST 线格式（载荷 + 幂等键）+ toast + 跳该表结构页", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    stub.on("POST", /\/api\/tables$/, () => envelope(tableDef("wo_new_table")));
    const { router } = mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_new_table" } });
    fireEvent.change(screen.getByLabelText("显示名"), { target: { value: "新表" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "record_id" } });
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(postCalls()).toHaveLength(1);
    });
    expect(postCalls()[0]?.body).toEqual({
      tableName: "wo_new_table",
      displayName: "新表",
      role: "MAIN",
      columns: [
        {
          columnName: "record_id",
          columnType: "varchar",
          length: 64,
          precision: null,
          scale: null,
          nullable: true,
          comment: null,
        },
      ],
      indexes: [],
    });
    expect(postCalls()[0]?.headers["idempotency-key"]).toBeTruthy();
    // 路由切换瞬间创建页与目标页的 Host 并存——在途提示两处同显，断言存在性即可
    expect(
      (await screen.findAllByText("草稿表已创建——生成方案并审核执行后生效")).length,
    ).toBeGreaterThan(0);
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables/wo_new_table");
    });
  });

  it("未保存离开拦截：初始态取消直接返回表清单（不弹确认）", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    const { router } = mountCreate();
    fireEvent.click(await screen.findByRole("button", { name: "取消" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables");
    });
    expect(screen.queryByText("放弃未保存的表定义？")).toBeNull();
  });

  it("未保存离开拦截：有改动先确认——留下原地不动，放弃才离开；创建成功后的跳转不被拦", async () => {
    await initLocale();
    stub = stubFetch();
    stubRegistry([]);
    stub.on("POST", /\/api\/tables$/, () => envelope(tableDef("wo_device")));
    const { router } = mountCreate();
    const name = await screen.findByLabelText("表名");
    fireEvent.change(name, { target: { value: "wo_device" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "device_no" } });
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    await screen.findByText("放弃未保存的表定义？");
    fireEvent.click(screen.getByRole("button", { name: "继续编辑" }));
    await waitFor(() => {
      expect(screen.queryByText("放弃未保存的表定义？")).toBeNull();
    });
    expect(router.state.location.pathname).toBe("/design/tables/new");
    // 输入保留（未因拦截丢失）
    expect(screen.getByLabelText("表名")).toHaveProperty("value", "wo_device");
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    await screen.findByText("放弃未保存的表定义？");
    fireEvent.click(screen.getByRole("button", { name: "放弃并离开" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/tables");
    });
    // 回到新建页重填并提交：创建成功后的跳转不触发离开拦截
    const again = mountCreate();
    fireEvent.change(await screen.findByLabelText("表名"), { target: { value: "wo_device" } });
    fireEvent.change(screen.getByLabelText("第 1 列 · 列名"), { target: { value: "device_no" } });
    fireEvent.click(screen.getByRole("button", { name: "创建草稿表" }));
    await waitFor(() => {
      expect(again.router.state.location.pathname).toBe("/design/tables/wo_device");
    });
    expect(screen.queryByText("放弃未保存的表定义？")).toBeNull();
  });
});
