// 发起向导第一步页测试（§5-1 WB3 行：类型树 isLaunchable 剪枝渲染〔禁用卡置灰 + 反查
// data null 未配置禁用态〕、搜索过滤、树加载错误态可重试、草稿角标失败静默、反查成功导航）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { renderWithRouter } from "../../../test/render-with-router";
import { WorkbenchLaunchPage } from "./index";

/** 请求桩统一在 afterEach 恢复——旧实现把 restore 放在 it 末尾，断言先失败会污染后续用例。 */
const activeStubs: Array<ReturnType<typeof stubFetch>> = [];

function trackedStub(): ReturnType<typeof stubFetch> {
  const stub = stubFetch();
  activeStubs.push(stub);
  return stub;
}

afterEach(() => {
  activeStubs.splice(0).forEach((stub) => stub.restore());
});

const envelope = (data: unknown, status = 200) => ({
  status,
  body: { code: 0, message: "OK", data, traceId: "t" },
});

const fullTree = [
  {
    typeCode: "60000",
    name: "告警类",
    level: 1,
    parentCode: "",
    prefix: null,
    sortNo: 1,
    status: "ENABLED",
    children: [
      {
        typeCode: "60100",
        name: "一网统管告警",
        level: 2,
        parentCode: "60000",
        prefix: "60",
        sortNo: 1,
        status: "ENABLED",
        children: [],
      },
      {
        typeCode: "60200",
        name: "二级告警",
        level: 2,
        parentCode: "60000",
        prefix: "62",
        sortNo: 2,
        status: "DISABLED",
        children: [],
      },
      {
        typeCode: "60300",
        name: "无前缀类型",
        level: 2,
        parentCode: "60000",
        prefix: null,
        sortNo: 3,
        status: "ENABLED",
        children: [],
      },
    ],
  },
  {
    typeCode: "20000",
    name: "营帐业务",
    level: 1,
    parentCode: "",
    prefix: null,
    sortNo: 2,
    status: "ENABLED",
    children: [
      {
        typeCode: "20100",
        name: "通用建单",
        level: 2,
        parentCode: "20000",
        prefix: "20",
        sortNo: 1,
        status: "ENABLED",
        children: [],
      },
    ],
  },
];

const errorBody = (status: number) => ({
  status,
  body: { code: (status * 100 + 1) as number, message: "boom", data: null, traceId: "t" },
});

function stubLaunchBase(opts?: { treeFail?: boolean; draftsFail?: boolean }) {
  const stub = trackedStub();
  stub.on("GET", /\/api\/wo-types\/tree/, () =>
    opts?.treeFail === true ? errorBody(500) : envelope(fullTree),
  );
  stub.on("GET", /\/api\/form-data\/drafts\?page=1&size=1/, () =>
    opts?.draftsFail === true ? errorBody(500) : envelope({ items: [], total: 0 }),
  );
  return stub;
}

beforeEach(async () => {
  await initLocale();
  localStorage.clear();
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("发起向导第一步", () => {
  it("类型树剪枝渲染：一级分组头 + 禁用卡置灰不可进第二步", async () => {
    stubLaunchBase();
    const { router } = renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: {
        "/workbench/launch": <WorkbenchLaunchPage />,
        "/workbench/launch/$formKey": <div>WORKSPACE_STUB</div>,
      },
    });
    await waitFor(() => {
      expect(screen.getByText("一网统管告警")).toBeTruthy();
      expect(screen.getByText("告警类")).toBeTruthy();
    });
    const enabled = screen.getByRole("button", { name: /一网统管告警/ }) as HTMLButtonElement;
    expect(enabled.disabled).toBe(false);
    const disabled = screen.getByRole("button", { name: /二级告警/ }) as HTMLButtonElement;
    expect(disabled.disabled).toBe(true);
    expect(screen.getByText("已停用")).toBeTruthy();
    const noPrefix = screen.getByRole("button", { name: /无前缀类型/ }) as HTMLButtonElement;
    expect(noPrefix.disabled).toBe(true);
    expect(router.state.location.pathname).toBe("/workbench/launch");
  });

  it("搜索本地过滤：未命中卡剔除", async () => {
    stubLaunchBase();
    renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: { "/workbench/launch": <WorkbenchLaunchPage /> },
    });
    await waitFor(() => expect(screen.getByText("一网统管告警")).toBeTruthy());
    fireEvent.change(screen.getByLabelText("搜索类型名称 / 编码"), { target: { value: "一网" } });
    await waitFor(() => {
      expect(screen.queryByText("通用建单")).toBeNull();
    });
    expect(screen.getByText("一网统管告警")).toBeTruthy();
  });

  it("树加载失败 = 错误态可重试", async () => {
    stubLaunchBase({ treeFail: true });
    renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: { "/workbench/launch": <WorkbenchLaunchPage /> },
    });
    await waitFor(() => expect(screen.getByText("类型树加载失败")).toBeTruthy());
    expect(screen.getByRole("button", { name: "重试" })).toBeTruthy();
  });

  it("草稿箱角标失败静默：入口可点且不冒泡", async () => {
    stubLaunchBase({ draftsFail: true });
    renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: { "/workbench/launch": <WorkbenchLaunchPage /> },
    });
    await waitFor(() => expect(screen.getByText("一网统管告警")).toBeTruthy());
    const draftsButton = screen.getByRole("button", { name: "草稿箱" }) as HTMLButtonElement;
    expect(draftsButton.textContent).toBe("草稿箱");
  });

  it("反查 data null → 卡「未配置表单」禁用态（§2-5-1 失败路径）", async () => {
    const stub = stubLaunchBase();
    stub.on("GET", /\/api\/wo-types\/20100\/form$/, () => envelope(null));
    renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: {
        "/workbench/launch": <WorkbenchLaunchPage />,
        "/workbench/launch/$formKey": <div>WORKSPACE_STUB</div>,
      },
    });
    await waitFor(() => expect(screen.getByText("通用建单")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: /通用建单/ }));
    await waitFor(() => {
      const card = screen.getByRole("button", { name: /通用建单/ }) as HTMLButtonElement;
      expect(card.disabled).toBe(true);
    });
    expect(screen.getAllByText("未配置表单").length).toBeGreaterThanOrEqual(1);
  });

  it("反查 404 → 同「未配置表单」禁用态", async () => {
    const stub = stubLaunchBase();
    stub.on("GET", /\/api\/wo-types\/20100\/form$/, () => ({
      status: 404,
      body: { code: 40422, message: "类型不存在", data: null, traceId: "t" },
    }));
    renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: {
        "/workbench/launch": <WorkbenchLaunchPage />,
        "/workbench/launch/$formKey": <div>WORKSPACE_STUB</div>,
      },
    });
    await waitFor(() => expect(screen.getByText("通用建单")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: /通用建单/ }));
    await waitFor(() => {
      const card = screen.getByRole("button", { name: /通用建单/ }) as HTMLButtonElement;
      expect(card.disabled).toBe(true);
    });
  });

  it("反查成功 → 导航第二步（携 typeCode/typeName 上下文）", async () => {
    const stub = stubLaunchBase();
    stub.on("GET", /\/api\/wo-types\/60100\/form$/, () =>
      envelope({ formKey: "w1", name: "告警表单" }),
    );
    const { router } = renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: {
        "/workbench/launch": <WorkbenchLaunchPage />,
        "/workbench/launch/$formKey": <div>WORKSPACE_STUB</div>,
      },
    });
    await waitFor(() => expect(screen.getByText("一网统管告警")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: /一网统管告警/ }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/workbench/launch/w1");
    });
    expect(router.state.location.search).toEqual({ typeCode: "60100", typeName: "一网统管告警" });
  });

  it("我发起的速览弹框：startedBy=mine 列表复用", async () => {
    const stub = stubLaunchBase();
    stub.on("GET", /\/api\/form-data\?startedBy=mine/, () =>
      envelope({
        items: [
          {
            businessKey: "WO-1",
            formKey: "w1",
            title: "机房告警",
            status: "PROCESSING",
            startedAt: "2026-11-14T01:02:03Z",
          },
        ],
        total: 1,
      }),
    );
    renderWithRouter({
      initialPath: "/workbench/launch",
      mounts: { "/workbench/launch": <WorkbenchLaunchPage /> },
    });
    await waitFor(() => expect(screen.getByText("一网统管告警")).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: "我发起的" }));
    await waitFor(() => {
      expect(screen.getByText("机房告警")).toBeTruthy();
      expect(screen.getByText("PROCESSING")).toBeTruthy();
    });
  });
});
