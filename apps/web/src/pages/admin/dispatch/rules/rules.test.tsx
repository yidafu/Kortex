import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../test/render-with-router";
import { DispatchRuleDetailPage } from "./detail";
import { DispatchRulesListPage } from "./index";
import { ensureDispatchRulesStrings } from "./strings";
import { DispatchRuleVersionsPage } from "./versions";

// 分派规则页族测试（列表渲染 + 筛选下推 / 详情只读渲染 + 发布/停用动作 / 版本页签当前版本高亮）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const rule = (overrides: Record<string, unknown> = {}) => ({
  id: 1,
  ruleKey: "alarm-org-first",
  version: 2,
  name: "告警工单组织优先",
  status: "PUBLISHED",
  steps: [
    {
      dispatcher: "org",
      config: { orgKey: "root.dispatch" },
      op: "REPLACE",
      runIf: "ALWAYS",
    },
    {
      dispatcher: "capacity",
      config: {},
      op: "INTERSECT",
      runIf: "ONLY_IF_EMPTY",
    },
  ],
  inputVars: [
    {
      varKey: "alarm_level",
      name: "告警级别",
      dataType: "TEXT",
      required: true,
      defaultValue: null,
      description: null,
    },
  ],
  condition: {
    op: "AND",
    children: [
      { op: "eq", var: "kx:time", value: "night" },
      {
        op: "NOT",
        child: { op: "contains", var: "tags", value: ["mute"] },
      },
    ],
  },
  conditionScript: null,
  geoListKeys: null,
  effectiveFrom: null,
  effectiveTo: null,
  versionNo: 7,
  createBy: "wang-wei",
  createTime: "2026-11-20T09:00:00Z",
  updateBy: "wang-wei",
  updateTime: "2026-11-21T10:30:00Z",
  ...overrides,
});

const draftRule = rule({ id: 2, ruleKey: "e2e-draft-rule", name: "e2e 草稿规则", status: "DRAFT" });

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return (
    <>
      <ToastHost />
      {node}
    </>
  );
}

beforeEach(async () => {
  await initLocale();
  ensureDispatchRulesStrings();
  clearToasts();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
  clearToasts();
});

describe("分派规则清单（/admin/dispatch/rules）", () => {
  it("清单渲染 + 行点击进详情 + 状态 Tag 中文映射", async () => {
    stub.on("GET", /\/api\/dispatch-rules(\?|$)/, () =>
      envelope({ items: [rule(), draftRule], page: 1, size: 20, total: 2, totalPages: 1 }),
    );
    const { router } = renderWithRouter({
      initialPath: "/admin/dispatch/rules",
      mounts: {
        "/admin/dispatch/rules": page(<DispatchRulesListPage />),
        "/admin/dispatch/rules/$id": page(<DispatchRuleDetailPage />),
      },
    });
    await waitFor(() => {
      expect(screen.getByText("告警工单组织优先")).toBeTruthy();
    });
    // 状态 Tag（筛选下拉 option 同名——getAllByText 避歧义）
    expect(screen.getAllByText("已发布").length).toBeGreaterThan(0);
    expect(screen.getAllByText("草稿").length).toBeGreaterThan(0);
    // 页头 desc 与分页条同文案（Pagination 内置「共 N 条」）——getAllByText
    expect(screen.getAllByText("共 2 条").length).toBe(2);
    // E2E 数据卫生：默认隐藏 e2e- 前缀行
    expect(screen.queryByText("e2e 草稿规则")).toBeNull();
    fireEvent.click(screen.getByText("告警工单组织优先"));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/dispatch/rules/1");
    });
  });

  it("筛选下推契约参数（keyword/status）+ 重置回空", async () => {
    stub.on("GET", /\/api\/dispatch-rules(\?|$)/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 1 }),
    );
    renderWithRouter({
      initialPath: "/admin/dispatch/rules",
      mounts: { "/admin/dispatch/rules": page(<DispatchRulesListPage />) },
    });
    // 路由化挂载初帧异步就绪——findByRole 等首帧
    fireEvent.change(await screen.findByRole("textbox", { name: "关键词（rule_key 模糊）" }), {
      target: { value: "alarm-org" },
    });
    fireEvent.change(screen.getByRole("combobox", { name: "状态" }), {
      target: { value: "PUBLISHED" },
    });
    fireEvent.click(screen.getByRole("button", { name: "查询" }));
    await waitFor(() => {
      const call = stub.calls.filter((call2) => call2.url.includes("/api/dispatch-rules")).at(-1);
      expect(call?.url).toContain("keyword=alarm-org");
      expect(call?.url).toContain("status=PUBLISHED");
      expect(call?.url).toContain("page=1");
    });
    fireEvent.click(screen.getByRole("button", { name: "重置" }));
    await waitFor(() => {
      const call2 = stub.calls.filter((call3) => call3.url.includes("/api/dispatch-rules")).at(-1);
      expect(call2?.url).not.toContain("keyword=");
      expect(call2?.url).not.toContain("status=");
    });
  });

  it("新建草稿：目录下拉 + POST 载体（ruleKey/name/steps 单步）+ 幂等头", async () => {
    stub.on("GET", /\/api\/dispatch-rules(\?|$)/, () =>
      envelope({ items: [], page: 1, size: 20, total: 0, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () =>
      envelope([
        {
          typeKey: "org",
          title: "组织子树圈人",
          family: "GENERATING",
          enabled: true,
          supportedRoles: ["HANDLER"],
          supportedOps: ["REPLACE", "UNION"],
          inputVarCount: 1,
          referencedRules: 0,
        },
      ]),
    );
    stub.on("POST", /\/api\/dispatch-rules$/, () => envelope(rule()));
    renderWithRouter({
      initialPath: "/admin/dispatch/rules",
      mounts: {
        "/admin/dispatch/rules": page(<DispatchRulesListPage />),
        "/admin/dispatch/rules/$id": page(<DispatchRuleDetailPage />),
      },
    });
    fireEvent.click(await screen.findByRole("button", { name: "新建规则" }));
    fireEvent.change(
      await screen.findByRole("textbox", { name: "规则键（kebab-case，创建后不可改）" }),
      {
        target: { value: "new-rule" },
      },
    );
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "新规则" },
    });
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.endsWith("/api/dispatch-rules"),
      );
      expect(post).toBeTruthy();
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      expect(post?.body).toMatchObject({
        ruleKey: "new-rule",
        name: "新规则",
        steps: [{ dispatcher: "org", op: "REPLACE", config: {} }],
      });
    });
  });
});

describe("分派规则详情（/admin/dispatch/rules/$id）", () => {
  function renderDetail() {
    stub.on("GET", /\/api\/dispatch-rules\/1$/, () => envelope(rule()));
    return renderWithRouter({
      initialPath: "/admin/dispatch/rules/1",
      mounts: {
        "/admin/dispatch/rules/$id": page(<DispatchRuleDetailPage />),
        "/admin/dispatch/rules/$id/versions": page(<DispatchRuleVersionsPage />),
      },
    });
  }

  it("只读渲染：基本信息 / 条件树结构化 / 步骤 / 入参声明", async () => {
    renderDetail();
    await waitFor(() => {
      expect(screen.getByText("告警工单组织优先")).toBeTruthy();
    });
    // 基本信息（规则键在页头 KeyCap 与基本信息卡各出现一次）
    expect(screen.getAllByText("alarm-org-first").length).toBe(2);
    expect(screen.getByText("v2（versionNo 7）")).toBeTruthy();
    // 条件树结构化（AND 组 + 叶子中文操作符 + NOT 组）
    expect(screen.getByText("全部满足")).toBeTruthy();
    expect(screen.getByText("不满足以下条件")).toBeTruthy();
    expect(screen.getByText("等于")).toBeTruthy();
    expect(screen.getByText("包含")).toBeTruthy();
    // 步骤：分派器键 + 集合语义 + 执行门槛
    expect(screen.getByText("步骤 1")).toBeTruthy();
    expect(screen.getByText("org")).toBeTruthy();
    expect(screen.getByText("替换（REPLACE）")).toBeTruthy();
    expect(screen.getByText("收窄（INTERSECT）")).toBeTruthy();
    expect(screen.getByText("累计集为空才执行")).toBeTruthy();
    // 步骤静态配置逐键结构化（不裸 dump）
    expect(screen.getByText("orgKey")).toBeTruthy();
    expect(screen.getByText("root.dispatch")).toBeTruthy();
    // 入参声明（表头「必填」列与单元格「必填」值同名——getAllByText）
    expect(screen.getByText("alarm_level")).toBeTruthy();
    expect(screen.getAllByText("必填").length).toBe(2);
    // 已发布只读注记 + 页签
    expect(screen.getByText("已发布版本不可修改——调整将另存新草稿")).toBeTruthy();
    expect(screen.getByRole("tab", { name: "版本" })).toBeTruthy();
  });

  it("发布：确认弹框 + POST 幂等头 + 成功 toast（仅草稿态有发布钮）", async () => {
    stub.on("GET", /\/api\/dispatch-rules\/1$/, () =>
      envelope(rule({ status: "DRAFT", version: 1 })),
    );
    stub.on("POST", /\/api\/dispatch-rules\/1\/publish$/, () => envelope(rule()));
    renderDetail();
    fireEvent.click(await screen.findByRole("button", { name: "发布" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/publish"));
      expect(post).toBeTruthy();
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      expect(screen.getByRole("status").textContent).toContain("已发布 v2");
    });
  });

  it("停用：确认 + POST + 影响提示 toast 回显", async () => {
    stub.on("POST", /\/api\/dispatch-rules\/1\/disable$/, () =>
      envelope({
        rule: rule({ status: "DISABLED" }),
        impactHint: "1 条流程节点引用本规则",
      }),
    );
    renderDetail();
    fireEvent.click(await screen.findByRole("button", { name: "停用" }));
    fireEvent.click(await screen.findByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/disable"));
      expect(post).toBeTruthy();
      expect(screen.getByRole("status").textContent).toContain("1 条流程节点引用本规则");
    });
  });

  it("复制：弹框 kebab 校验 + POST copy 载体（newRuleKey）", async () => {
    stub.on("POST", /\/api\/dispatch-rules\/1\/copy$/, () =>
      envelope(rule({ id: 9, ruleKey: "copy-rule", status: "DRAFT", version: 1 })),
    );
    renderDetail();
    fireEvent.click(await screen.findByRole("button", { name: "复制" }));
    fireEvent.change(await screen.findByRole("textbox", { name: "新规则键（kebab-case）" }), {
      target: { value: "Copy Rule" },
    });
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("kebab-case");
    });
    fireEvent.change(screen.getByRole("textbox", { name: "新规则键（kebab-case）" }), {
      target: { value: "copy-rule" },
    });
    fireEvent.click(screen.getByRole("button", { name: "确认" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.url.includes("/copy"));
      expect(post?.body).toMatchObject({ newRuleKey: "copy-rule" });
      expect(screen.getByRole("status").textContent).toContain("copy-rule");
    });
  });

  it("页签切版本：导航到子路由 URL", async () => {
    const { router } = renderDetail();
    fireEvent.click(await screen.findByRole("tab", { name: "版本" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/dispatch/rules/1/versions");
    });
  });
});

describe("分派规则版本（/admin/dispatch/rules/$id/versions）", () => {
  it("版本降序列表 + 当前版本徽标高亮", async () => {
    stub.on("GET", /\/api\/dispatch-rules\/1$/, () => envelope(rule()));
    stub.on("GET", /\/api\/dispatch-rules\/1\/versions$/, () =>
      envelope([
        rule({ version: 3, status: "DRAFT", versionNo: 9 }),
        rule(),
        rule({ version: 1, status: "DISABLED", versionNo: 3 }),
      ]),
    );
    renderWithRouter({
      initialPath: "/admin/dispatch/rules/1/versions",
      mounts: {
        "/admin/dispatch/rules/$id/versions": page(<DispatchRuleVersionsPage />),
      },
    });
    await waitFor(() => {
      expect(screen.getByText("v3")).toBeTruthy();
    });
    expect(screen.getAllByText("当前").length).toBe(1);
    expect(screen.getByText("v1")).toBeTruthy();
    expect(screen.getByText("已停用")).toBeTruthy();
  });
});

describe("分派规则草稿编辑器（详情页「编辑」态——PUT + 组合管道）", () => {
  // 目录两形：org 生成型（REPLACE/UNION，configSchema 键集单键）+ active 收窄型（仅 INTERSECT，null schema）
  const catalog = [
    {
      typeKey: "org",
      title: "组织子树圈人",
      family: "GENERATING",
      enabled: true,
      supportedRoles: ["HANDLER"],
      supportedOps: ["REPLACE", "UNION"],
      inputVarCount: 1,
      referencedRules: 1,
    },
    {
      typeKey: "active",
      title: "在职收窄",
      family: "NARROWING",
      enabled: true,
      supportedRoles: ["HANDLER"],
      supportedOps: ["INTERSECT"],
      inputVarCount: 0,
      referencedRules: 0,
    },
  ];
  const orgDetail = {
    typeKey: "org",
    title: "组织子树圈人",
    family: "GENERATING",
    enabled: true,
    supportedRoles: ["HANDLER"],
    supportedOps: ["REPLACE", "UNION"],
    inputVars: [{ varKey: "orgKeys", name: "组织键集", dataType: "ORG", required: false }],
    configSchema: {
      type: "object",
      title: "组织子树圈人",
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
    referencedRules: [],
    recentDecisions7d: 0,
  };
  const activeDetail = {
    ...orgDetail,
    typeKey: "active",
    title: "在职收窄",
    family: "NARROWING",
    supportedOps: ["INTERSECT"],
    inputVars: [],
    configSchema: { type: "null", title: "在职收窄" },
    mappableKeys: [],
  };

  /** 编辑器夹具：单 org 步骤草稿（条件/入参/geo 按用例覆写） */
  const draft = (overrides: Record<string, unknown> = {}) =>
    rule({
      id: 2,
      ruleKey: "draft-rule",
      name: "可编辑草稿",
      status: "DRAFT",
      versionNo: 5,
      steps: [
        { dispatcher: "org", config: { orgKey: "root.dispatch" }, op: "REPLACE", runIf: "ALWAYS" },
      ],
      inputVars: [],
      condition: null,
      conditionScript: null,
      geoListKeys: null,
      ...overrides,
    });

  function renderEditor(fixture: unknown): void {
    stub.on("GET", /\/api\/dispatch-rules\/2$/, () => envelope(fixture));
    stub.on("GET", /\/api\/dispatch-dispatchers$/, () => envelope(catalog));
    stub.on("GET", /\/api\/dispatch-dispatchers\/org$/, () => envelope(orgDetail));
    stub.on("GET", /\/api\/dispatch-dispatchers\/active$/, () => envelope(activeDetail));
    stub.on("GET", /\/api\/region-lists$/, () => envelope([]));
    renderWithRouter({
      initialPath: "/admin/dispatch/rules/2",
      mounts: { "/admin/dispatch/rules/$id": page(<DispatchRuleDetailPage />) },
    });
  }

  async function openEditor(fixture: unknown): Promise<void> {
    renderEditor(fixture);
    fireEvent.click(await screen.findByRole("button", { name: "编辑" }));
    await screen.findByRole("textbox", { name: "名称" });
    // 目录查询就绪（分派器下拉选项到位——下拉原生 select 选项未挂时 value 断言失真）
    await waitFor(() => {
      expect(screen.getByRole("combobox", { name: "选择分派器…" }).textContent).toContain("active");
    });
  }

  it("已发布详情无编辑入口（40935 设计不变式）；草稿出现入口并进入编辑态", async () => {
    stub.on("GET", /\/api\/dispatch-rules\/1$/, () => envelope(rule()));
    renderWithRouter({
      initialPath: "/admin/dispatch/rules/1",
      mounts: { "/admin/dispatch/rules/$id": page(<DispatchRuleDetailPage />) },
    });
    await screen.findByText("告警工单组织优先");
    expect(screen.queryByRole("button", { name: "编辑" })).toBeNull();
    expect(screen.getByText("已发布版本不可修改——调整将另存新草稿")).toBeTruthy();

    await openEditor(draft());
    expect((screen.getByRole("textbox", { name: "名称" }) as HTMLInputElement).value).toBe(
      "可编辑草稿",
    );
    // 步骤卡：分派器 / 集合语义 / 执行门槛 三下拉 + 配置卡（configSchema 键集）
    expect(screen.getByRole("combobox", { name: "分派器 1" })).toBeTruthy();
    expect((screen.getByRole("combobox", { name: "分派器 1" }) as HTMLSelectElement).value).toBe(
      "org",
    );
    expect(screen.getByText("orgKeys")).toBeTruthy();
    expect(screen.getByText("可映射")).toBeTruthy();
  });

  it("保存：PUT 载体（versionNo 乐观锁 + 条件保形 + runIf 缺省省略 + 幂等头），成功退出编辑态", async () => {
    await openEditor(
      draft({
        condition: { op: "AND", children: [{ op: "eq", var: "city", value: "shenzhen" }] },
      }),
    );
    stub.on("PUT", /\/api\/dispatch-rules\/2$/, () => envelope(draft({ versionNo: 6 })));
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "改名草稿" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && call.url.endsWith("/api/dispatch-rules/2"),
      );
      expect(put).toBeTruthy();
      expect(put?.headers["idempotency-key"]).toBeTruthy();
      const body = (put?.body ?? {}) as Record<string, unknown>;
      expect(body.versionNo).toBe(5);
      expect(body.name).toBe("改名草稿");
      expect(body.geoListKeys).toBeNull();
      expect(body.inputVars).toEqual([]);
      expect(body.condition).toEqual({
        op: "AND",
        children: [{ op: "eq", var: "city", value: "shenzhen" }],
      });
      const steps = (body.steps ?? []) as Record<string, unknown>[];
      expect(steps).toEqual([
        { dispatcher: "org", config: { orgKey: "root.dispatch" }, op: "REPLACE" },
      ]);
      expect(steps[0]).not.toHaveProperty("runIf");
      expect(screen.getByRole("status").textContent).toContain("草稿已保存");
    });
    // 保存成功退出编辑态（onSaved → 只读卡片回归 + 编辑入口复现）
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "编辑" })).toBeTruthy();
    });
  });

  it("组合步骤：添加分派器步骤（op 选项随目录 supportedOps 收窄）+ null schema 免配置提示", async () => {
    await openEditor(draft());
    stub.on("PUT", /\/api\/dispatch-rules\/2$/, () => envelope(draft({ versionNo: 6 })));
    fireEvent.change(screen.getByRole("combobox", { name: "选择分派器…" }), {
      target: { value: "active" },
    });
    fireEvent.click(screen.getByRole("button", { name: "添加步骤" }));
    expect(await screen.findByText("步骤 2")).toBeTruthy();
    // active detail 查询就绪后渲染 null schema 免配置提示
    expect(await screen.findByText("该分派器无静态配置键（免配置类）")).toBeTruthy();
    // active 仅 INTERSECT——步骤 2 集合语义自动取首个 supportedOp
    expect((screen.getByRole("combobox", { name: "集合语义 2" }) as HTMLSelectElement).value).toBe(
      "INTERSECT",
    );
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && call.url.endsWith("/api/dispatch-rules/2"),
      );
      expect(put).toBeTruthy();
      const steps = ((put?.body ?? {}) as { steps?: Record<string, unknown>[] }).steps ?? [];
      expect(steps.length).toBe(2);
      expect(steps[1]).toEqual({ dispatcher: "active", config: {}, op: "INTERSECT" });
    });
  });

  it("客户端预检：首步 INTERSECT 拦截（42255 镜像，不发 PUT）", async () => {
    await openEditor(
      draft({
        steps: [{ dispatcher: "active", config: {}, op: "INTERSECT", runIf: "ALWAYS" }],
      }),
    );
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    expect(screen.getByRole("alert").textContent).toContain("首步不可用 INTERSECT");
    expect(
      stub.calls.some((call) => call.method === "PUT" && call.url.includes("/dispatch-rules")),
    ).toBe(false);
  });

  it("版本冲突 40902 → 专文案（刷新重试指引）", async () => {
    await openEditor(draft());
    stub.on("PUT", /\/api\/dispatch-rules\/2$/, () => ({
      status: 409,
      body: { code: 40902, message: "规则版本冲突", traceId: "t" },
    }));
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("版本冲突");
      expect(screen.getByRole("alert").textContent).toContain("刷新");
    });
  });

  it("深层条件树锁定保形（嵌套/取反原样回写）；清空重建为平铺叶子后可编辑", async () => {
    const deep = {
      op: "AND",
      children: [
        { op: "eq", var: "kx:time", value: "night" },
        { op: "NOT", child: { op: "contains", var: "tags", value: ["mute"] } },
      ],
    };
    await openEditor(draft({ condition: deep }));
    // 提示为整句文案——正则部分匹配
    expect(screen.getByText(/当前条件树含嵌套/)).toBeTruthy();
    expect(screen.getByRole("button", { name: "清空重建" })).toBeTruthy();
    // 深树只读渲染可见（NOT 组）
    expect(screen.getByText("不满足以下条件")).toBeTruthy();
    stub.on("PUT", /\/api\/dispatch-rules\/2$/, () => envelope(draft({ versionNo: 6 })));
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && call.url.endsWith("/api/dispatch-rules/2"),
      );
      expect(((put?.body ?? {}) as { condition?: unknown }).condition).toEqual(deep);
    });

    // 清空重建 → 空叶子预检 → 添加叶子 → 平铺树回写
    fireEvent.click(await screen.findByRole("button", { name: "编辑" }));
    await screen.findByRole("textbox", { name: "名称" });
    fireEvent.click(screen.getByRole("button", { name: "清空重建" }));
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    expect(screen.getByRole("alert").textContent).toContain("至少保留一个条件行");
    fireEvent.click(screen.getByRole("button", { name: "添加条件" }));
    fireEvent.change(await screen.findByRole("textbox", { name: "条件变量 1" }), {
      target: { value: "level" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "条件值 1" }), {
      target: { value: "3" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.filter(
        (call) => call.method === "PUT" && call.url.endsWith("/api/dispatch-rules/2"),
      );
      const last = put.at(-1);
      expect(((last?.body ?? {}) as { condition?: unknown }).condition).toEqual({
        op: "AND",
        children: [{ op: "eq", var: "level", value: "3" }],
      });
    });
  });

  it("脚本条件：三态互斥切换 + 空脚本预检 + conditionScript 回写（condition 清空）", async () => {
    await openEditor(
      draft({ condition: { op: "AND", children: [{ op: "eq", var: "city", value: "shenzhen" }] } }),
    );
    fireEvent.click(screen.getByRole("radio", { name: "脚本" }));
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    expect(screen.getByRole("alert").textContent).toContain("需填写条件脚本");
    fireEvent.change(screen.getByRole("textbox", { name: "脚本" }), {
      target: { value: "function evaluate(ctx){return true}" },
    });
    stub.on("PUT", /\/api\/dispatch-rules\/2$/, () => envelope(draft({ versionNo: 6 })));
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find(
        (call) => call.method === "PUT" && call.url.endsWith("/api/dispatch-rules/2"),
      );
      expect(put).toBeTruthy();
      const body = (put?.body ?? {}) as { condition?: unknown; conditionScript?: string };
      expect(body.condition).toBeNull();
      expect(body.conditionScript).toBe("function evaluate(ctx){return true}");
    });
  });
});
