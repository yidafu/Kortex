// P6.1 Playwright 主链路（2026-11-05 裁定最小 E2E，一期验收门禁组件）：
// 设计器搭表单 → 发布 → 渲染器回填提交。终断点 = preview 提交试算 toast 回显
// （不落库——FD6 预览口径；真建单属 WB3 向导链 = 主链路运行态延伸段候选，P6.4 批）。
//
// 前置资产经 API 供给（E2E 惯例——前置不走 UI，主链路只走被测面）：
// - 工单类型二级节点（Check03：恰 1 绑定 + 限二三级 + 前缀启用）；
// - ACTIVE 注册表 + 两列（Check12：强制全绑定 + 类型相容）——建→审→执走真审核通道
//   （POST /tables → generate → approve → execute，DDL 真执行）。
// 表单↔类型绑定无 UI 入口（可测性缺口）→ 建单后经
// PUT /forms/{key}/binding 补位；发布校验链 Check01–13 全真。
import { expect, test, type APIRequestContext } from "@playwright/test";
import { E2E_RUN_ID, e2eWindowKey } from "./helpers/seed";

// 后端端口覆盖（缺省 8080——见 playwright.config E2E_BACKEND_PORT 注；helper 缺省随 PORT 对齐，
// 否则只设 PORT 时探针仍打 8080 残留进程——2026-11-25 实证 beforeAll 60s 超时三连红）
const API =
  process.env.E2E_BACKEND_URL ?? `http://127.0.0.1:${process.env.E2E_BACKEND_PORT ?? "8080"}/api`;

/** 主链路运行窗口键（10..99 两数字段）：wo_type 段值语法 + 前缀 4 位 UQ + 分钟级滚动——
 * 90 个窗口循环复用；同窗重跑 / 跨窗残留数据冲突时清 kortex2 库重启后端即可。
 * 2026-11-15 批次 3：窗口计算收口到 helpers/seed，CI 可设 E2E_WINDOW_KEY 钉死窗口做回归对照；
 * 本地不设时行为不变（仍按真实分钟滚动，以保留同窗幂等收养语义）。 */
const windowKey = e2eWindowKey();
const woRootCode = `${windowKey}0000`;
const woChildCode = `${windowKey}0100`;
const woPrefix = `E${windowKey}`;
const tableName = `k2_e2e_main_${windowKey}`;
// 幂等收养（2026-11-14）：类型绑定守卫 40422 实证——90 分钟窗循环重访时类型仍绑上一轮表单，
// DDL 只增不删 + 类型单值绑定 → 新表单永不可绑。收养语义 = 反查 /wo-types/{code}/form 命中即
// 采纳既有表单；①-⑥ 跳过的是「UI 重建步骤」（类型已绑、DDL 只增不删，重建不可行），
// **不是免检**：⓪ 与 ⑥ 会读回断言发布态/版本/绑定，避免主链路在重跑时空跑成假绿。
let formKey = `e2e-main-${E2E_RUN_ID}`;
let adopted = false;
const formName = "E2E 主链路表单";

/** 信封解包 API 助手（平台信封 {code,message,data}；code≠0 且不在容忍集即抛——前置 fail-fast） */
async function api<T>(
  request: APIRequestContext,
  method: "GET" | "POST" | "PUT",
  path: string,
  data?: unknown,
  tolerate: readonly number[] = [],
): Promise<T> {
  const response = await request.fetch(`${API}${path}`, {
    method,
    data,
    headers: { "X-Actor-Id": "SYSTEM" },
  });
  const body = (await response.json()) as { code: number; message: string; data: T };
  if (body.code !== 0 && !tolerate.includes(body.code)) {
    throw new Error(`前置 API 失败 ${method} ${path} → ${body.code} ${body.message}`);
  }
  return body.data;
}

/** 只读探测（信封 code≠0 → null——存在性检查用） */
async function tryGet<T>(request: APIRequestContext, path: string): Promise<T | null> {
  const response = await request.fetch(`${API}${path}`, {
    headers: { "X-Actor-Id": "SYSTEM" },
  });
  const text = await response.text();
  if (text === "") return null; // 200 空体 = 信封 data null 通道（WoTypeBoundForm 未绑定实证位）
  const body = JSON.parse(text) as { code: number; data: T };
  return body.code === 0 ? body.data : null;
}

test.beforeAll(async ({ request }) => {
  // 工单类型：一级容器 + 二级业务节点（Check03 全满足：level 2 + ENABLED〔创建缺省〕+ prefix）；
  // 真幂等 = 存在性探测先行（tryGet 命中即复用）——窗口键 90 分钟周期内重跑同键，容忍表
  // [42236] 作 belt-and-braces 双保险（42236 = type_code / prefix 已存在）
  if ((await tryGet(request, `/wo-types/${woRootCode}`)) === null) {
    await api(
      request,
      "POST",
      "/wo-types",
      {
        typeCode: woRootCode,
        name: `E2E 根类型 ${windowKey}`,
        parentCode: null,
        prefix: null,
        sortNo: 0,
      },
      undefined,
      [42236],
    );
  }
  if ((await tryGet(request, `/wo-types/${woChildCode}`)) === null) {
    await api(
      request,
      "POST",
      "/wo-types",
      {
        typeCode: woChildCode,
        name: `E2E 表单类型 ${windowKey}`,
        parentCode: woRootCode,
        prefix: woPrefix,
        sortNo: 1,
      },
      undefined,
      [42236],
    );
  }

  // 数据表：草稿注册 → 方案生成 → 人工审核通过 → 执行（真 DDL 建表 + 结构版本登记 → ACTIVE）；
  // 已 ACTIVE 则整段跳过（同窗口重跑幂等）
  const existing = await tryGet<{ status: string }>(request, `/tables/${tableName}`);
  if (existing === null || existing.status !== "ACTIVE") {
    await api(
      request,
      "POST",
      "/tables",
      {
        tableName,
        displayName: "E2E 主链路表",
        role: "MAIN",
        columns: [
          { columnName: "issue_title", columnType: "varchar", length: 128, nullable: true },
          { columnName: "issue_count", columnType: "int", nullable: true },
        ],
      },
      undefined,
      [40926],
    );
    const plan = await api<{ planId: number }>(request, "POST", "/schema-plans/generate", {
      tableName,
    });
    await api(request, "POST", `/schema-plans/${plan.planId}/approve`);
    const executed = await api<{ status: string }>(
      request,
      "POST",
      `/schema-plans/${plan.planId}/execute`,
    );
    if (executed.status !== "SUCCESS") {
      throw new Error(`DDL 执行未成功：${executed.status}`);
    }
  }
});

test("主链路：设计器搭表单 → 发布 → 渲染器回填提交", async ({ page, request }) => {
  // ---------- ⓪ 收养探测（类型已绑 = 上一轮资产在场——formKey 换轨收养） ----------
  const boundForm = await tryGet<{ formKey?: string }>(request, `/wo-types/${woChildCode}/form`);
  if (boundForm?.formKey) {
    formKey = boundForm.formKey;
    adopted = true;
    // 收养态资产完整性读回：被采纳的既有表单必须已发布、有版本号、且仍绑定本窗口工单类型。
    // 旧实现命中收养后 ①-⑥ 全部 early-return，仅剩预览 + toast 仍算 1 passed（P6.1 基线空跑）。
    let def = await api<{
      formKey: string;
      status: string;
      currentVersion: number;
      woTypeCode: string | null;
    }>(request, "GET", `/forms/${formKey}`);
    // 上轮若停在「停用」步骤（测试中断），先复位——否则收养探测会把 PUBLISHED 断言打成红
    if (def.status === "DISABLED") {
      await api(request, "POST", `/forms/${formKey}/enable`);
      def = await api(request, "GET", `/forms/${formKey}`);
    }
    expect(def.formKey).toBe(formKey);
    expect(def.status).toBe("PUBLISHED");
    expect(def.currentVersion).toBeGreaterThan(0);
    expect(def.woTypeCode).toBe(woChildCode);
  }

  // ---------- ① 独立新建页：创建表单（POST /forms + Idempotency-Key 走真后端；成功直接进设计器） ----------
  await test.step("创建表单", async () => {
    if (adopted) return;
    await page.goto("/design/forms/new");
    await page.getByLabel("表单键").fill(formKey);
    await page.getByLabel("名称").fill(formName);
    await page.getByRole("button", { name: "保存" }).click();
    await expect(page).toHaveURL(new RegExp(`/design/forms/${formKey}`));
  });

  // ---------- ② 工单类型绑定补位（无 UI 入口 → API 补位；Check03 前置，属已知缺口） ----------
  await test.step("绑定工单类型（API 补位）", async () => {
    if (adopted) return;
    await api(request, "PUT", `/forms/${formKey}/binding`, { woTypeCode: woChildCode });
  });

  // ---------- ③ 进设计器：块目录 + 两个字段（string 主类型 + integer） ----------
  await test.step("进入设计器并建内容块", async () => {
    if (adopted) return;
    // ① 已落设计器；② 的绑定 API 在页面装载后发生——重载让绑定态进入设计器（与旧「清单行点设计」同时序）
    await page.reload();
    await expect(page.getByRole("button", { name: "保存" })).toBeVisible();
    // 建块（Check13 前置）：未分组节头「+ 内容块」→ 内联小表单
    await page.getByRole("button", { name: "+ 内容块" }).click();
    await page.getByLabel("新块名称").fill("基本信息");
    await page.getByRole("button", { name: "确定" }).click();
    await expect(page.getByText("基本信息", { exact: true })).toBeVisible();
  });

  await test.step("添加字段：问题描述（string）与 处理数量（integer）", async () => {
    if (adopted) return;
    // 块分节渲染在未分组之前（blockGroups 序）——first() = 块节头添加入口（携带默认归属块）
    const addFromBlock = page.getByRole("button", { name: "添加字段" }).first();
    await addFromBlock.click();
    let dialog = page.getByRole("dialog");
    await expect(dialog).toContainText("添加字段");
    // 数据类型缺省 string；归属内容块经节头入口预选「基本信息」
    await dialog.getByLabel("字段标识").fill("issue_title");
    await dialog.getByLabel("字段名称").fill("问题描述");
    await dialog.getByRole("button", { name: "添加", exact: true }).click();
    await expect(page.getByRole("button", { name: "字段 问题描述" })).toBeVisible();

    await addFromBlock.click();
    dialog = page.getByRole("dialog");
    await dialog.getByLabel("数据类型").selectOption("integer");
    await dialog.getByLabel("字段标识").fill("issue_count");
    await dialog.getByLabel("字段名称").fill("处理数量");
    await dialog.getByRole("button", { name: "添加", exact: true }).click();
    await expect(page.getByRole("button", { name: "字段 处理数量" })).toBeVisible();
  });

  // ---------- ④ storage 卡绑定编辑器：主表声明 + 逐字段列绑定（Check12 强制全绑定前置） ----------
  await test.step("绑定数据表与列", async () => {
    if (adopted) return;
    await page.getByRole("button", { name: "字段 问题描述" }).click();
    await page.getByLabel("主表").selectOption(tableName);
    await page.getByLabel("列绑定 issue_title").selectOption("issue_title");
    await page.getByLabel("列绑定 issue_count").selectOption("issue_count");
  });

  // ---------- ④a 栅格：块列数 2 + 问题描述跨 2 列（布局树 columns/fieldSpans 落库） ----------
  await test.step("栅格布局：块 2 列 + 字段跨 2 列", async () => {
    if (adopted) return;
    await page.getByLabel("块列数 基本信息").selectOption("2");
    await page.getByRole("button", { name: "字段 问题描述" }).click();
    await page.getByLabel("跨列数").selectOption("2");
  });

  // ---------- ④b 布局断言（面板三段落码批——页面满高 + 属性卡区独立滚）----------
  await test.step("布局：页面满高不出滚动条 + 属性卡区独立滚", async () => {
    // 收养态未走 ③ 的 UI 建字段，深链直进设计器（被收养表单含同名字段——主链路种子恒有）
    if (adopted) await page.goto(`/design/forms/${formKey}`);
    await page.getByRole("button", { name: "字段 问题描述" }).click();
    const viewport = page.viewportSize();
    expect(viewport).not.toBeNull();
    // 页面级不出滚动条：document.scrollHeight ≤ 视口高 +1（AppShell 顶栏 48px 让位口径）
    const scrollHeight = await page.evaluate(() => document.documentElement.scrollHeight);
    expect(scrollHeight).toBeLessThanOrEqual(viewport!.height + 1);
    // 属性卡区独立滚：溢出成立 + 滚到底保存/发布仍可见（面板头与 meta-bar 常驻——T0.4）
    const body = page.locator("[data-kx-property-scroll]");
    await expect(body).toBeVisible();
    const overflow = await body.evaluate((el) => ({
      scrollHeight: el.scrollHeight,
      clientHeight: el.clientHeight,
    }));
    expect(overflow.scrollHeight).toBeGreaterThan(overflow.clientHeight);
    await body.evaluate((el) => el.scrollTo(0, el.scrollHeight));
    await expect(page.getByRole("button", { name: "保存" })).toBeVisible();
    await expect(page.getByRole("button", { name: "发布" })).toBeVisible();
  });

  // ---------- ⑤ 保存（单次 PUT /draft：fields + layout〔块目录〕+ bindings〔含声明行〕，真后端单事务落库） ----------
  await test.step("保存", async () => {
    if (adopted) return;
    await page.getByRole("button", { name: "保存" }).click();
    // 脏横幅消退 + 无失败横幅；表结构就绪标 = 服务端绑定完备性投影回读
    await expect(page.getByText("有未保存修改")).toBeHidden();
    await expect(page.getByText("保存失败")).toBeHidden();
    await expect(page.getByText("表结构就绪").first()).toBeVisible(); // meta-bar 徽标 + 就绪卡双呈现——strict mode 取首
    // 主表声明行随单事务保存落库（fieldKey="" + columnName=""）——重载不再靠叶子绑定反推
    const bindings = await api<Array<{ fieldKey: string; tableName: string; columnName: string }>>(
      request,
      "GET",
      `/forms/${formKey}/bindings`,
    );
    expect(
      bindings.some(
        (binding) =>
          binding.fieldKey === "" && binding.tableName === tableName && binding.columnName === "",
      ),
    ).toBe(true);
  });

  // ---------- ⑥ 发布（200 载荷 {published, version} → PublishResultDialog） ----------
  await test.step("发布", async () => {
    if (adopted) {
      // 收养态不重走 UI 发布（表单已发布且类型单值绑定），但必须读回断言发布产物在案：
      // 版本列表非空且最新版本号与 FormDef.currentVersion 对齐，否则 ⑥ 仍是空跑。
      const def = await api<{ currentVersion: number }>(request, "GET", `/forms/${formKey}`);
      const versions = await api<Array<{ version: number }>>(
        request,
        "GET",
        `/forms/${formKey}/versions`,
      );
      expect(versions.length).toBeGreaterThan(0);
      expect(Math.max(...versions.map((v) => v.version))).toBe(def.currentVersion);
      return;
    }
    await page.getByRole("button", { name: "发布" }).click();
    const resultDialog = page.getByRole("dialog");
    // 校验不过时标题为「发布校验未过」+ issues 分组——直接断言成功标题使失败可辨
    await expect(resultDialog.getByRole("heading", { name: "发布成功" })).toBeVisible();
    await expect(resultDialog.getByText("已占用")).toContainText("v1");
    await resultDialog.getByRole("button", { name: "关闭" }).click();
  });

  // ---------- ⑥b 状态门禁：停用 → 只读（inert + 写动作禁用）→ 启用 ----------
  await test.step("状态门禁：停用 → 只读 → 启用", async () => {
    await page.getByRole("button", { name: "停用" }).click();
    await expect(page.getByText("表单已停用——只读")).toBeVisible();
    await expect(page.getByRole("button", { name: "保存" })).toBeDisabled();
    await expect(page.getByRole("button", { name: "发布" })).toBeDisabled();
    await expect(page.locator("[data-kx-designer-body]")).toHaveAttribute("inert", "");
    await page.getByRole("button", { name: "启用" }).click();
    await expect(page.getByText("表单已停用——只读")).toBeHidden();
    await expect(page.getByRole("button", { name: "保存" })).toBeEnabled();
  });

  // ---------- ⑦ 预览填报页：DynamicForm 渲染断言（块分节 + 字段呈现） ----------
  await test.step("预览页渲染", async () => {
    await page.goto(`/design/forms/${formKey}/preview`);
    await expect(page.getByRole("heading", { name: formName })).toBeVisible();
    await expect(page.locator('[data-kx-field="issue_title"]')).toBeVisible();
    await expect(page.locator('[data-kx-field="issue_title"]')).toContainText("问题描述");
    await expect(page.locator('[data-kx-field="issue_count"]')).toBeVisible();
    // 栅格：块 2 列 + 问题描述跨 2 列（预览本地组装直接消费 schema 的 columns/span）
    if (!adopted) {
      await expect(page.locator('[data-columns="2"]').first()).toBeVisible();
      await expect(page.locator('[data-kx-span="2"]').first()).toBeVisible();
    }
  });

  // ---------- ⑧ 回填提交：提交试算 toast 回显（FD6 不落库——本期终断点） ----------
  await test.step("回填提交（试算回显）", async () => {
    await page.getByLabel("问题描述").fill("E2E 告警确认");
    await page.getByLabel("处理数量").fill("3");
    await page.getByRole("button", { name: "提交试算" }).click();
    await expect(
      page.getByRole("status").filter({ hasText: "试算回显：2 字段（预览不落库）" }),
    ).toBeVisible();
  });
});
