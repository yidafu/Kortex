// 分派器目录页组件测试（stubFetch 只桩 fetch 层——清单三族渲染 / 详情四块 / 启停失败回弹 / 清单失败重试 / ?type= 深链预选）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { clearToasts, ToastHost } from "@kortex/ui";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../test/render-with-router";
import { DispatcherCatalogPage } from "./index";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const catalogItem = (typeKey: string, overrides: Record<string, unknown> = {}) => ({
  typeKey,
  title: `${typeKey}-标题`,
  family: "GENERATING",
  enabled: true,
  supportedRoles: ["HANDLER", "REVIEWER", "CC"],
  supportedOps: ["REPLACE", "UNION", "INTERSECT"],
  inputVarCount: 1,
  referencedRules: 2,
  ...overrides,
});

const detail = (typeKey: string) => ({
  typeKey,
  title: `${typeKey}-标题`,
  family: "GENERATING",
  enabled: true,
  supportedRoles: ["HANDLER", "REVIEWER", "CC"],
  supportedOps: ["REPLACE", "UNION", "INTERSECT"],
  inputVars: [
    {
      varKey: "orgKeys",
      name: "组织键集",
      dataType: "ORG",
      dictKey: null,
      required: false,
      defaultValue: null,
      description: null,
    },
  ],
  configSchema: {
    type: "object",
    title: "组织键集",
    properties: {
      orgKeys: {
        type: "array",
        title: "组织键集",
        items: { type: "string" },
        "x-keyCatalog": "ORG",
      },
    },
  },
  mappableKeys: ["orgKeys"],
  referencedRules: [
    {
      ruleKey: "grid-rescue",
      name: "网格派单-抢修",
      version: 2,
      status: "PUBLISHED",
      stepIndex: 0,
    },
  ],
  recentDecisions7d: 1204,
});

let stub: ReturnType<typeof stubFetch>;

function renderPage(
  initialPath = "/admin/dispatch/dispatchers",
): ReturnType<typeof renderWithRouter> {
  // 路由化装配（页面消费 useSearch ?type= 深链——无 Router 上下文 useSearch 即抛）
  return renderWithRouter({
    initialPath,
    mounts: {
      "/admin/dispatch/dispatchers": (
        <>
          <ToastHost />
          <DispatcherCatalogPage />
        </>
      ),
    },
  });
}

describe("分派器目录页", () => {
  afterEach(() => {
    stub.restore();
    clearToasts();
  });

  it("清单三族分组渲染 + 默认选中首条详情四块", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () =>
      envelope([
        catalogItem("org"),
        catalogItem("role"),
        catalogItem("active", {
          family: "NARROWING",
          supportedOps: ["INTERSECT"],
          inputVarCount: 0,
        }),
        catalogItem("capacity", { family: "SPECIAL", enabled: false }),
      ]),
    );
    stub.on("GET", /\/api\/dispatch-dispatchers\/org$/, () => envelope(detail("org")));

    renderPage();

    // 侧栏分组标题（生成型 / 收窄型 / 特殊）与条目
    await waitFor(() => {
      expect(screen.getByText(/生成型（REPLACE \/ UNION）/)).toBeDefined();
      expect(screen.getByText(/收窄型（仅 INTERSECT）/)).toBeDefined();
      expect(screen.getByText(/特殊（停用 \/ 随批）/)).toBeDefined();
    });
    expect(screen.getByText("org-标题")).toBeDefined();
    expect(screen.getByText("capacity-标题")).toBeDefined();
    // 详情块：声明入参表 + 配置参数 + 被引用（默认选中首条 org）
    await waitFor(() => {
      expect(screen.getByText(/声明入参 inputSchema/)).toBeDefined();
      expect(screen.getByText(/配置参数 · 逐键渲染/)).toBeDefined();
      expect(screen.getByText(/被引用 · 1 条规则/)).toBeDefined();
    });
    expect(screen.getByText("grid-rescue")).toBeDefined();
    expect(screen.getByText("第 1 步")).toBeDefined();
    // 可映射键派生 + 近 7 日决策透出
    expect(screen.getAllByText("可映射").length).toBeGreaterThan(0);
    expect(screen.getByText(/近 7 日决策/)).toBeDefined();
    expect(screen.getByText("1204")).toBeDefined();
  });

  it("停用条目灰显 + 启停失败回弹 toast（非乐观置位）", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () =>
      envelope([catalogItem("org", { enabled: false })]),
    );
    stub.on("GET", /\/api\/dispatch-dispatchers\/org$/, () =>
      envelope({ ...detail("org"), enabled: false }),
    );
    stub.on("PUT", /\/api\/dispatch-dispatchers\/org\/status/, () => ({
      status: 404,
      body: { code: 40435, message: "分派器未注册", traceId: "t" },
    }));

    renderPage();

    await waitFor(() => {
      expect(screen.getByText("grid-rescue")).toBeDefined();
    });
    fireEvent.click(screen.getByRole("button", { name: "启用" }));
    // 失败 → toast 报错；详情未翻转为启用（查询未失效——非乐观置位）
    await waitFor(() => {
      expect(screen.getByText(/启停失败，开关已回弹/)).toBeDefined();
    });
    expect(screen.getByRole("button", { name: "启用" })).toBeDefined();
  });

  it("启停成功 → affectedRules 与清单失效重取", async () => {
    await initLocale();
    stub = stubFetch();
    let enabledState = true;
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () =>
      envelope([catalogItem("org", { enabled: enabledState })]),
    );
    stub.on("GET", /\/api\/dispatch-dispatchers\/org$/, () =>
      envelope({ ...detail("org"), enabled: enabledState }),
    );
    stub.on("PUT", /\/api\/dispatch-dispatchers\/org\/status/, () => {
      enabledState = false;
      return envelope({ typeKey: "org", enabled: false, affectedRules: 6 });
    });

    renderPage();

    await waitFor(() => {
      expect(screen.getByText("grid-rescue")).toBeDefined();
    });
    fireEvent.click(screen.getByRole("button", { name: "停用（引用 1 条规则）" }));
    await waitFor(() => {
      expect(screen.getByText(/启停已生效/)).toBeDefined();
    });
    // PUT 载荷形态（enabled 布尔体 + typeKey 路径）
    const putCall = stub.calls.find((call) => call.method === "PUT");
    expect(putCall?.body).toEqual({ enabled: false });
    expect(putCall?.url).toContain("/dispatch-dispatchers/org/status");
    // 失效重取后详情刷新为停用态
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "启用" })).toBeDefined();
    });
  });

  it("清单取数失败 → 错误态 + 重试按钮（降级只读面）", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () => ({
      status: 500,
      body: { code: 50001, message: "内部错误", traceId: "t" },
    }));

    renderPage();

    await waitFor(() => {
      expect(screen.getByText(/目录取数失败/)).toBeDefined();
      expect(screen.getByRole("button", { name: "重试" })).toBeDefined();
    });
  });

  it("清单前端切片分页（端点无分页参数降级）：翻页切换切片 + 选中详情不丢", async () => {
    await initLocale();
    stub = stubFetch();
    // 12 条 × pageSize 10 → 两页切片（0..9 / 10..11）
    const catalog = Array.from({ length: 12 }, (_, index) =>
      catalogItem(`disp-${String(index).padStart(2, "0")}`),
    );
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () => envelope(catalog));
    stub.on("GET", /\/api\/dispatch-dispatchers\/disp-00$/, () => envelope(detail("disp-00")));
    stub.on("GET", /\/api\/dispatch-dispatchers\/disp-09$/, () => envelope(detail("disp-09")));

    renderPage();

    // 第 1 页切片：disp-09 可见、disp-10 不在切片；total 自前端清单长度计数
    await waitFor(() => {
      expect(screen.getByText("disp-09-标题")).toBeDefined();
    });
    expect(screen.queryByText("disp-10-标题")).toBeNull();
    expect(screen.getByText("共 12 条")).toBeDefined();
    // 选中第 10 条（切片内最后一条）→ 详情区渲染选中项
    fireEvent.click(screen.getByText("disp-09-标题"));
    await waitFor(() => {
      expect(screen.getByText(/disp-09-标题 · disp-09/)).toBeDefined();
    });
    // 翻页 → 第 2 页切片：选中项 disp-09 不在当前页——详情保留选中渲染，不强制跳页
    fireEvent.click(screen.getByRole("button", { name: "下一页" }));
    await waitFor(() => {
      expect(screen.getByText("disp-10-标题")).toBeDefined();
    });
    expect(screen.queryByText("disp-09-标题")).toBeNull();
    expect(screen.getByText(/disp-09-标题 · disp-09/)).toBeDefined();
  });

  it("深链 ?type=<typeKey> 预选详情（规则编辑器/绑定侧跳转锚）", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () =>
      envelope([catalogItem("org"), catalogItem("role")]),
    );
    stub.on("GET", /\/api\/dispatch-dispatchers\/role$/, () => envelope(detail("role")));

    renderPage("/admin/dispatch/dispatchers?type=role");

    // 预选 role 而非默认首条 org——详情区直接渲染 role 四块
    await waitFor(() => {
      expect(screen.getByText(/role-标题 · role/)).toBeDefined();
    });
    expect(screen.queryByText(/org-标题 · org/)).toBeNull();
  });
});
