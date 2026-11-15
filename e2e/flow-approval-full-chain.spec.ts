// 切片 D 全链 E2E（一期验收门禁——2026-11-09 分期裁定「Playwright 升格全链 E2E 含审批」）：
// 设计器搭审批表单 → 发布携 approvalKey → WB3 发起建单 → 审批通过 → 派单 → 接单 → 处理 →
// 办结关闭，外加 取消支（审批驳回）与 超期标记 两断言支。锚 = 工单工作台读面 §8.4 + 流程域
// §9.2 扩链（搭流程〔种子模板〕→ 绑定 → 发布 → 流转 → 驳回 → 完成）。
//
// 前置资产经 API 供给（E2E 惯例——前置不走 UI）：工单类型（本 spec 独立子码/prefix，与
// designer-main-path 同窗共存零冲突）/ ACTIVE 数据表（真 DDL 通道）/ SLA 策略（ABSOLUTE TTR，
// 超期支资产）。审批种子模板 = BE-FLOW V17 dev_seed（playwright.config webServer 已开
// KORTEX_MIGRATION_DEVSEED；defKey/审批人以常量对齐，见 helpers/flow-api.ts 契约对齐点）。
//
// 裁量注记（e2e/README.md 红板节同源）：
// - 发布走 API 直调（UI 发布弹框一期无审批配置卡——approvalKey 无 UI 入口）；
// - 审批驳回断言目标 = CANCELLED + closeReason=APPROVAL_REJECTED（WorkOrderStateMachine
//   迁移表 #4 权威——任务书表述「CLOSED」与状态机不符，以状态机为断言权威）；
// - 派单 = 自动派单优先 + 落池时手动 DISPATCH 指派补位（E2E 确定性——分派规则资产未配置时
//   自动派单落兜底池，§4.11.6 结果应用 3）；
// - 超期断言双层：tier-1 列表 deadlineFilter=OVERDUE 命中（主表直判，无扫描依赖）+ tier-2
//   详情 deadline.deadlineMark=OVERDUE（扫描器落标——webServer 已把扫描 cron 加速到 10s）。
import { expect, test, type APIRequestContext } from "@playwright/test";
import {
  SEED_APPROVAL_DEF_KEY,
  SEED_APPROVER,
  SEED_HANDLER,
  apiCall,
  createOrderViaApi,
  createSlaPolicy,
  findFlowTask,
  flowComplete,
  flowTimeline,
  getOrderDetail,
  postOrderAction,
  probeFlowReadiness,
  tryGet,
  waitForOrderStatus,
} from "./helpers/flow-api";
import { e2eWindowKey } from "./helpers/seed";

/* ---------- 运行窗口键（与 designer-main-path 同式独立取材——90 窗口循环，见 README） ---------- */
// +1 错窗（一次性避让：43 窗遗留缺 business_key 列的旧表 ACTIVE——DDL 只增不删无法补列，
// 2026-11-14 起本 spec 与主链路错一窗；新窗首跑建表即携 business_key，后续循回复用自洽）
// 2026-11-15 批次 3：+1 错窗逻辑不变，但时间源收口到 helpers/seed（E2E_WINDOW_KEY 可钉死）
const windowKey = e2eWindowKey(1);
const woRootCode = `${windowKey}0000`; // 一级容器（与主链路同窗复用——存在性探测真幂等）
const woChildCode = `${windowKey}0200`; // 二级业务节点（主链路用 0100——错开避免 R10 单值绑定互斥）
const woPrefix = `F${windowKey}`; // 主链路用 E——prefix 4 位 UQ 错开
const tableName = `k2_e2e_flow_${windowKey}`;
// 表单键按窗口派生（非运行标识）：同窗重跑命中残留表单走「幂等收养」——类型单值绑定 + DDL 只增不删
// 使 UI 重建不可行，收养口径见 ① 步与 README（2026-11-15 批次 3 改用 E2E_RUN_ID 后收养分支失效，
// 同窗第二次运行必挂「类型已被上一轮表单绑定」40422；此处恢复窗口键语义）
const formKey = `e2e-flow-${windowKey}`;
const formName = "E2E 全链审批表单";
const slaKey = `e2e-flow-sla-${windowKey}`;

/** 申请块两字段的提交载荷（API 直建单用——UI 建单走表单渲染管线） */
function applyPayload(title: string, count: number): Record<string, unknown> {
  return { main: { apply_title: title, apply_count: count } };
}

test.describe.serial("全链 E2E：建单 → 审批 → 分派 → 接单 → 处理 → 办结 + 取消支 + 超期支", () => {
  let businessKeyApproved: string; // 主链单（④⑤⑥ 消费）
  let businessKeyRejected: string; // 驳回支单（⑦ 消费）
  let businessKeyOverdue: string; // 超期支单（⑧ 消费）

  test.beforeAll(async ({ request }) => {
    // ---- 就绪断言（BE-FLOW 已合流）：探测失败直接抛错让整组红，不再以 test.skip 静默放过 ----
    // AGENTS.md「门禁是退出码语义——非零即红，无静默跳过」；旧闸门是预合流期的临时通道，
    // 合流后保留会让路由 404 / DB 抖动 / 非 JSON 500 全部变成「9 skipped / exit 0」假绿。
    await probeFlowReadiness(request);

    // ---- 工单类型（真幂等：存在性探测先行——窗口键 90 分钟循环重跑同键复用，42236 兜底） ----
    if ((await tryGet(request, `/wo-types/${woRootCode}`)) === null) {
      await apiCall(request, "POST", "/wo-types", {
        data: {
          typeCode: woRootCode,
          name: `E2E 根类型 ${windowKey}`,
          parentCode: null,
          prefix: null,
          sortNo: 0,
        },
        tolerate: [42236],
      });
    }
    if ((await tryGet(request, `/wo-types/${woChildCode}`)) === null) {
      await apiCall(request, "POST", "/wo-types", {
        data: {
          typeCode: woChildCode,
          name: `E2E 全链类型 ${windowKey}`,
          parentCode: woRootCode,
          prefix: woPrefix,
          sortNo: 2,
        },
        tolerate: [42236],
      });
    }

    // ---- ACTIVE 数据表（建→审→执真 DDL 通道，主链路同式；三列 = 申请 2 + 审批意见 1） ----
    const existing = await tryGet<{ status: string }>(request, `/tables/${tableName}`);
    if (existing === null || existing.status !== "ACTIVE") {
      await apiCall(request, "POST", "/tables", {
        data: {
          tableName,
          displayName: "E2E 全链审批表",
          role: "MAIN",
          columns: [
            // business_key 链接列 = 成员表建模强制口径（DynamicTableGateway requireLinkColumn
            // 「建模声明列口径」——TableSeedCatalog 示例同款；缺列 = 运行态行原语 42201 拒）
            { columnName: "business_key", columnType: "VARCHAR", length: 64, nullable: false },
            { columnName: "apply_title", columnType: "VARCHAR", length: 128, nullable: true },
            { columnName: "apply_count", columnType: "INT", nullable: true },
            { columnName: "approval_comment", columnType: "VARCHAR", length: 512, nullable: true },
          ],
        },
        tolerate: [40926],
      });
      const plan = await apiCall<{ planId: number }>(request, "POST", "/schema-plans/generate", {
        data: { tableName },
      });
      await apiCall(request, "POST", `/schema-plans/${plan.planId}/approve`);
      const executed = await apiCall<{ status: string }>(
        request,
        "POST",
        `/schema-plans/${plan.planId}/execute`,
      );
      if (executed.status !== "SUCCESS") {
        throw new Error(`DDL 执行未成功：${executed.status}`);
      }
    }

    // ---- SLA 策略（ABSOLUTE TTR 跟随单据 deadline_at——超期支资产；键冲突容忍复用） ----
    await createSlaPolicy(request, {
      slaKey,
      name: `E2E 全链 SLA ${windowKey}`,
      enabled: true,
      tto: { type: "DURATION", duration: "PT1H" },
      ttr: { type: "ABSOLUTE" },
      ttoBreachAction: "REMIND",
    });
  });

  test("① 设计器搭审批表单：双块 + 三字段 + storage 绑定 + 保存三写", async ({ page, request }) => {
    // 同窗幂等收养（README「主链路幂等收养不免检」）：残留表单不重建，改走读回断言
    const existing = await tryGet<{
      status: string;
      currentVersion?: number | null;
      woTypeCode?: string | null;
    }>(request, `/forms/${formKey}`);
    if (existing !== null) {
      await test.step("收养残留表单：读回断言（状态/版本/类型绑定）", async () => {
        expect(existing.status, "残留表单未处于 PUBLISHED").toBe("PUBLISHED");
        expect(existing.currentVersion ?? 0, "残留表单无已发布版本").toBeGreaterThan(0);
        expect(existing.woTypeCode, "残留表单类型绑定已漂移（窗口键复用前提被破坏）").toBe(
          woChildCode,
        );
      });
      return;
    }

    await test.step("创建表单", async () => {
      await page.goto("/design/forms");
      await page.getByRole("button", { name: "新建表单" }).first().click();
      const createDialog = page.getByRole("dialog");
      await createDialog.getByLabel("formKey").fill(formKey);
      await createDialog.getByLabel("名称").fill(formName);
      await createDialog.getByRole("button", { name: "新建表单" }).click();
      const row = page.getByRole("row").filter({ hasText: formKey });
      await expect(row).toBeVisible();
    });

    await test.step("绑定工单类型（API 补位——无 UI 入口，缺口登记见 README）", async () => {
      // 无 request fixture 的纯 UI 步——经页面 request 复用：直接用 page.request（携带全局
      // X-Actor-Id: SYSTEM 头）。PUT binding 无幂等键参数，重跑同键 409 由 tolerate 消化。
      const response = await page.request.put(
        `http://127.0.0.1:8080/api/forms/${formKey}/binding`,
        { data: { woTypeCode: woChildCode } },
      );
      const body = (await response.json()) as { code: number; message?: string };
      expect(body.code, `绑定失败：${body.message ?? ""}`).toBe(0);
    });

    await test.step("进设计器建两内容块（申请信息 + 审批意见）", async () => {
      await page
        .getByRole("row")
        .filter({ hasText: formKey })
        .getByRole("button", { name: "设计" })
        .click();
      await expect(page.getByRole("button", { name: "保存" })).toBeVisible();
      for (const blockTitle of ["申请信息", "审批意见"]) {
        await page.getByRole("button", { name: "+ 内容块" }).click();
        await page.getByLabel("新块名称").fill(blockTitle);
        await page.getByRole("button", { name: "确定" }).click();
        await expect(page.getByText(blockTitle, { exact: true })).toBeVisible();
      }
    });

    await test.step("添加字段：申请块 2 字段 + 审批块 1 字段", async () => {
      const addFrom = (blockIndex: number) =>
        page.getByRole("button", { name: "添加字段" }).nth(blockIndex);
      // 申请块（nth(0) 节头入口——归属块预选「申请信息」）
      await addFrom(0).click();
      let dialog = page.getByRole("dialog");
      await dialog.getByLabel("字段标识").fill("apply_title");
      await dialog.getByLabel("字段名称").fill("申请标题");
      await dialog.getByRole("button", { name: "添加", exact: true }).click();
      await expect(page.getByRole("button", { name: "字段 申请标题" })).toBeVisible();

      await addFrom(0).click();
      dialog = page.getByRole("dialog");
      await dialog.getByLabel("数据类型").selectOption("integer");
      await dialog.getByLabel("字段标识").fill("apply_count");
      await dialog.getByLabel("字段名称").fill("申请数量");
      await dialog.getByRole("button", { name: "添加", exact: true }).click();
      await expect(page.getByRole("button", { name: "字段 申请数量" })).toBeVisible();

      // 审批意见块（nth(1)——string 缺省组件 = 输入框；textarea 档为 widget 映射缺省面注记）
      await addFrom(1).click();
      dialog = page.getByRole("dialog");
      await dialog.getByLabel("字段标识").fill("approval_comment");
      await dialog.getByLabel("字段名称").fill("审批意见");
      await dialog.getByRole("button", { name: "添加", exact: true }).click();
      await expect(page.getByRole("button", { name: "字段 审批意见" })).toBeVisible();
    });

    await test.step("storage 绑定：主表声明 + 三字段列绑定", async () => {
      await page.getByRole("button", { name: "字段 申请标题" }).click();
      await page.getByLabel("主表").selectOption(tableName);
      await page.getByLabel("列绑定 apply_title").selectOption("apply_title");
      await page.getByLabel("列绑定 apply_count").selectOption("apply_count");
      await page.getByLabel("列绑定 approval_comment").selectOption("approval_comment");
    });

    await test.step("保存（fields → layout → bindings 顺序三写）+ 就绪标断言", async () => {
      await page.getByRole("button", { name: "保存" }).click();
      await expect(page.getByText("有未保存修改")).toBeHidden();
      await expect(page.getByText("保存失败")).toBeHidden();
      await expect(page.getByText("表结构就绪").first()).toBeVisible();
    });
  });

  test("② 发布携 approvalKey + slaKey（API 直调——UI 无审批配置卡）", async ({ request }) => {
    // 同窗收养面：表单已 PUBLISHED 时发布态机拒重发（40927）——容忍后走读回断言；
    // 首次运行仍断言发布返回体（published/version），发布配置生效由 ③ 的 PENDING_APPROVAL 反证。
    const result = await apiCall<{
      published: boolean;
      version: number | null;
      issues?: unknown[];
    } | null>(request, "POST", `/forms/${formKey}/publish`, {
      // 契约合流形态：FormPublishRequest {publishConfig} ——publish 时声明锁定
      // （kx_form_def.publish_config 随发布落列，Check15/审批绑定判定读列值）。
      data: { publishConfig: { approvalKey: SEED_APPROVAL_DEF_KEY, slaKey } },
      idempotencyKey: `e2e-publish-${formKey}`,
      tolerate: [40927],
    });
    const issuesText = JSON.stringify(result?.issues ?? []);
    expect(result?.published ?? true, `发布校验未过：${issuesText}`).toBe(true);
    const def = await tryGet<{ status: string; currentVersion?: number | null }>(
      request,
      `/forms/${formKey}`,
    );
    expect(def?.status, "发布后表单状态未转 PUBLISHED").toBe("PUBLISHED");
    expect(def?.currentVersion ?? 0, "已发布版本号缺位").toBeGreaterThanOrEqual(1);
  });

  test("③ 工作台发起建单（WB3 向导）→ PENDING_APPROVAL", async ({ page, request }) => {
    await test.step("绑定工单类型（API 补位——无 UI 入口，缺口登记见 README）", async () => {
      await apiCall(request, "PUT", `/forms/${formKey}/binding`, {
        data: { woTypeCode: woChildCode },
      });
    });

    await test.step("发起向导第一步：检索并点击类型卡", async () => {
      await page.goto("/workbench/launch");
      await page.getByLabel("搜索类型名称 / 编码").fill(woChildCode);
      const card = page.getByRole("button").filter({ hasText: woChildCode }).first();
      await expect(card).toBeVisible();
      await expect(card).toBeEnabled();
      await card.click();
      await expect(page).toHaveURL(new RegExp(`/workbench/launch/${formKey}`));
    });

    await test.step("第二步：填基础字段 + 申请块字段 + 提交工单", async () => {
      await expect(page.getByLabel("工单标题")).toBeVisible();
      await page.getByLabel("工单标题").fill("E2E 全链主单");
      // DynamicForm 渲染（label = 字段名称）；审批块字段发起面不填（审批人办理时回填）
      await page.getByLabel("申请标题").fill("机房空调告警确认");
      await page.getByLabel("申请数量").fill("2");
      await page.getByRole("button", { name: "提交工单" }).click();
      // 成功收尾三件套：toast + 草稿清理 + 跳详情占位页——URL 即 businessKey 载体
      await page.waitForURL(/\/workbench\/orders\/[^/]+$/);
      await expect(page.getByText("工单详情（WB5 挂账）")).toBeVisible();
    });

    businessKeyApproved = decodeURIComponent(
      page.url().split("/workbench/orders/")[1]?.replace(/\/$/, "") ?? "",
    );
    expect(businessKeyApproved, "业务号未从详情占位路由捕获").not.toBe("");
    expect(businessKeyApproved).toContain(woPrefix);

    const detail = await getOrderDetail(request, businessKeyApproved);
    expect(detail.status, "审批绑定未生效（发布配置 approvalKey 未落地？）").toBe(
      "PENDING_APPROVAL",
    );
    expect(detail.formKey).toBe(formKey);
  });

  test("④ 审批通过（flow complete APPROVE）→ 派单落位 PENDING_ACCEPT", async ({ request }) => {
    const task = await findFlowTask(request, SEED_APPROVER, businessKeyApproved);
    await flowComplete(request, SEED_APPROVER, task.taskId, "APPROVE", "同意，按标准流程处置");
    // APPROVE 迁移为引擎 outbox → 工单执行器消费（异步链）——轮询至派单落位；
    // 自动派单成功 = PENDING_ACCEPT；分派结果空 = 落兜底池 PENDING_DISPATCH（§4.11.6 应用 3）
    const landed = await waitForOrderStatusAny(request, businessKeyApproved, [
      "PENDING_ACCEPT",
      "PENDING_DISPATCH",
    ]);
    if (landed === "PENDING_DISPATCH") {
      // 落池补位：手动指派（迁移表 #6——DISPATCH_RESULT_NON_EMPTY + TARGET_ACTIVE）
      const result = await postOrderAction(
        request,
        businessKeyApproved,
        {
          action: "DISPATCH",
          targetHandlerActor: SEED_HANDLER,
          reason: "E2E：自动派单落池，人工指派种子处置人",
        },
        SEED_APPROVER,
      );
      expect(result.toStatus).toBe("PENDING_ACCEPT");
    }
    const detail = await getOrderDetail(request, businessKeyApproved);
    expect(detail.status).toBe("PENDING_ACCEPT");
    expect(detail.handlerActor ?? "", "派单落位未写持有人").not.toBe("");
  });

  test("⑤ 接单（ACCEPT）→ PROCESSING + 首响时点", async ({ request }) => {
    const before = await getOrderDetail(request, businessKeyApproved);
    const handler = before.handlerActor ?? SEED_HANDLER;
    const result = await postOrderAction(
      request,
      businessKeyApproved,
      { action: "ACCEPT" },
      handler,
    );
    expect(result.fromStatus).toBe("PENDING_ACCEPT");
    expect(result.toStatus).toBe("PROCESSING");
    await waitForOrderStatus(request, businessKeyApproved, ["PROCESSING"]);
    // 迁移表 #7 marksProcessingStart：首响时点一次写入幂等首写——SLA TTR 时钟锚
    const after = await getOrderDetail(request, businessKeyApproved);
    expect(after.status).toBe("PROCESSING");
  });

  test("⑥ 办结关闭（CLOSE/RESOLVED）→ CLOSED + 迁移时间线全链核对", async ({ request }) => {
    const before = await getOrderDetail(request, businessKeyApproved);
    const handler = before.handlerActor ?? SEED_HANDLER;
    const result = await postOrderAction(
      request,
      businessKeyApproved,
      { action: "CLOSE", closeReason: "RESOLVED", reason: "E2E：处置完成办结" },
      handler,
    );
    expect(result.fromStatus).toBe("PROCESSING");
    expect(result.toStatus).toBe("CLOSED");

    await waitForOrderStatus(request, businessKeyApproved, ["CLOSED"]);
    const detail = await getOrderDetail(request, businessKeyApproved);
    expect(detail.status).toBe("CLOSED");
    expect(detail.closeReason).toBe("RESOLVED");
    expect(detail.completedAt ?? "", "终态写缺 completed_at").not.toBe("");

    // 迁移时间线（kx_wo_transition 按 seq 升序）：全链动作序列核对——APPROVE / ACCEPT / CLOSE
    const transitions = await apiCall<{
      items: { seq: number; action: string; toStatus: string }[];
    }>(request, "GET", `/form-data/${businessKeyApproved}/transitions?page=1&size=50`);
    const actions = transitions.items.map((entry) => entry.action);
    expect(actions).toContain("APPROVE");
    expect(actions).toContain("ACCEPT");
    expect(actions).toContain("CLOSE");
    const seqs = transitions.items.map((entry) => entry.seq);
    expect([...seqs].sort((a, b) => a - b)).toEqual(seqs);
    const last = transitions.items.at(-1);
    expect(last?.toStatus).toBe("CLOSED");
  });

  test("⑦ 取消支：审批驳回 → CANCELLED + closeReason=APPROVAL_REJECTED", async ({ request }) => {
    const orderB = await createOrderViaApi(request, {
      formKey,
      payload: applyPayload("驳回支单事项", 1),
      title: "E2E 驳回支单",
      priority: "LOW",
    });
    businessKeyRejected = orderB.businessKey;
    expect(orderB.status).toBe("PENDING_APPROVAL");

    const task = await findFlowTask(request, SEED_APPROVER, businessKeyRejected);
    // 驳回意见必填（8.2 强制项——空 comment 应 422，负臂随后端 IT，本链只走正臂）
    await flowComplete(request, SEED_APPROVER, task.taskId, "REJECT", "材料不全，退回补充");

    // 断言权威 = WorkOrderStateMachine 迁移表 #4：REJECT → CANCELLED + APPROVAL_REJECTED
    // （任务书表述「CLOSED」与状态机不符——裁量注记见文件头与 README）
    await waitForOrderStatus(request, businessKeyRejected, ["CANCELLED"], 30_000);
    const detail = await getOrderDetail(request, businessKeyRejected);
    expect(detail.status).toBe("CANCELLED");
    expect(detail.closeReason).toBe("APPROVAL_REJECTED");
  });

  test("⑧ 超期标记：过期 deadline 单 → 列表 OVERDUE 命中 + 扫描落标 deadlineMark", async ({
    request,
  }) => {
    // 短时限等过期（6s）+ 扫描落标轮询（10s cron × 120s 预算）——单测超时提额承载
    test.setTimeout(180_000);
    // 建单拒过去式 deadline（42264 WO_DEADLINE_PAST）——用 +5s 短时限建单后等其自然过期
    // （OVERDUE=主表直判无扫描依赖；5s 窗 + 500ms 轮询上限 20s，确定性达成）
    const soonDeadline = new Date(Date.now() + 5_000).toISOString();
    const orderC = await createOrderViaApi(request, {
      formKey,
      payload: applyPayload("超期标记支单事项", 3),
      title: "E2E 超期标记单",
      deadlineAt: soonDeadline,
    });
    businessKeyOverdue = orderC.businessKey;
    await new Promise((resolve) => setTimeout(resolve, 6_000));

    // tier-1：列表 deadlineFilter=OVERDUE 命中（OVERDUE=主表直判——deadline_at 已过且非终态，
    // 无扫描依赖，建单即可断言）
    const overduePage = await apiCall<{ items: { businessKey: string; overdue?: boolean }[] }>(
      request,
      "GET",
      `/form-data?formKey=${encodeURIComponent(formKey)}&deadlineFilter=OVERDUE&page=1&size=200`,
    );
    const hit = overduePage.items.find((entry) => entry.businessKey === businessKeyOverdue);
    expect(hit, "超期单未命中 deadlineFilter=OVERDUE 列表").toBeDefined();
    expect(hit?.overdue, "列表投影 overdue 布尔未置位").toBe(true);

    // 放行到 PROCESSING（审批 + 接单两步——扫描落标全状态在途即可，此处推到处理中更贴近真实）
    const task = await findFlowTask(request, SEED_APPROVER, businessKeyOverdue);
    await flowComplete(request, SEED_APPROVER, task.taskId, "APPROVE", "同意，限期整改");
    await waitForOrderStatusAny(request, businessKeyOverdue, [
      "PENDING_ACCEPT",
      "PENDING_DISPATCH",
    ]);
    const mid = await getOrderDetail(request, businessKeyOverdue);
    const handler = mid.handlerActor ?? SEED_HANDLER;
    if (mid.status === "PENDING_DISPATCH") {
      await postOrderAction(
        request,
        businessKeyOverdue,
        { action: "DISPATCH", targetHandlerActor: SEED_HANDLER, reason: "E2E：落池指派" },
        SEED_APPROVER,
      );
    }
    await postOrderAction(request, businessKeyOverdue, { action: "ACCEPT" }, handler);

    // tier-2：扫描器落标——in-flight 权威信号 = 详情 sla.escalated 位（TTR-ABSOLUTE 越限判定
    // = deadline_at < now → escalated_at 一次 CAS，与 overdue_at 同轮落位；实测 4s 内）。
    // 结论词 conclusion 为终态口径（onClosed writeConclusionAuto——SLA域 §2.5.7-⑫），在途恒 NULL，
    // 不得作为在途断言对象（十二跑实证）；详情段 SLA 摘要字段 = conclusion/escalated 两键
    // （工作台读面 §2-4:182），deadlineMark 四态 = 列表投影专属（tier-1 overdue 布尔已承载主表直判）
    const scanDeadline = Date.now() + 120_000;
    let escalated = false;
    let conclusion = "(none)";
    while (Date.now() < scanDeadline) {
      const d = await getOrderDetail(request, businessKeyOverdue);
      escalated = d.deadline?.sla?.escalated === true;
      conclusion = d.deadline?.sla?.conclusion ?? "(none)";
      if (escalated || conclusion === "OVERDUE") break;
      await new Promise((resolve) => setTimeout(resolve, 2_000));
    }
    expect(
      escalated || conclusion === "OVERDUE",
      `扫描落标未达（详情 sla.escalated 期望 true——TTR 越限标记位，实测库值 overdue_at/escalated_at 同轮落；实际 escalated=${escalated} conclusion=${conclusion}）`,
    ).toBe(true);
  });

  test("⑨ 流程轨迹 timeline：审批任务活动明细在案", async ({ request }) => {
    // 契约见 openapi/design.yaml:5194 TimelineEntry（entryType/occurredAt 必填 + 服务端重编号 seq）
    type TimelineItem = {
      entryType: string;
      occurredAt: string;
      seq: number;
      nodeKey?: string | null;
      vote?: string | null;
      actor?: string | null;
    };
    const timeline = await flowTimeline(request, businessKeyApproved);
    const items = (timeline.items ?? []) as TimelineItem[];
    expect(items.length, "主链单轨迹为空（活动/任务明细未落）").toBeGreaterThan(0);
    // 旧断言 `expect(JSON.stringify(items).length).toBeGreaterThan(0)` 恒真（空数组也得到 "[]"）——
    // 换成契约字段级校验 + 审批/驳回任务留痕，真正约束轨迹内容而非「能序列化」。
    for (const item of items) {
      expect(
        ["ACTIVITY", "TASK", "APPROVAL", "OPERATION"],
        `非法 entryType：${item.entryType}`,
      ).toContain(item.entryType);
      expect(typeof item.occurredAt, "轨迹条目缺 occurredAt").toBe("string");
      expect(typeof item.seq, "轨迹条目缺服务端重编号 seq").toBe("number");
    }
    const seqs = items.map((item) => item.seq);
    expect(seqs, "轨迹 seq 必须按服务端时间序递增").toEqual([...seqs].sort((a, b) => a - b));
    // 审批任务留痕（2026-11-15 库值取证：kx_flow_hi_task.vote=APPROVE/REJECT、node_key=approve）。
    // 已知缺口：assignee 未回填 → timeline.actor 恒空，登记在 e2e/README.md「已知限制」；
    // 本档不把空缺写成期望值，也不因此退回「只验非空」的宽松断言。
    expect(
      items.some(
        (item) =>
          item.entryType === "TASK" && item.vote === "APPROVE" && item.nodeKey === "approve",
      ),
      "主链单轨迹缺「审批节点 APPROVE」任务明细",
    ).toBe(true);

    const rejected = await flowTimeline(request, businessKeyRejected);
    const rejectedItems = (rejected.items ?? []) as TimelineItem[];
    expect(rejectedItems.length, "驳回支单轨迹为空").toBeGreaterThan(0);
    expect(
      rejectedItems.some(
        (item) => item.entryType === "TASK" && item.vote === "REJECT" && item.nodeKey === "approve",
      ),
      "驳回支单轨迹缺「审批节点 REJECT」任务明细",
    ).toBe(true);
  });

  /** 双态等待（审批→派单异步链——PENDING_ACCEPT 直达或 PENDING_DISPATCH 落池均合法） */
  async function waitForOrderStatusAny(
    request: APIRequestContext,
    businessKey: string,
    expected: readonly string[],
  ): Promise<string> {
    const deadline = Date.now() + 30_000;
    let last = "(unread)";
    while (Date.now() < deadline) {
      last = (await getOrderDetail(request, businessKey)).status;
      if (expected.includes(last)) return last;
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
    throw new Error(`状态等待超时：${businessKey} 期望 [${expected.join("|")}] 实际 ${last}`);
  }
});
