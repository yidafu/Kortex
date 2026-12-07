// R15-6 运行态按节点渲染 E2E（验收判据 = 节点差异 + 在途隔离——流程表单设计核心设计 §14.2 R15-6 行 /
// §14.3「在途隔离断言为必须项」）。
//
// 链路：建表（真 DDL 通道）→ 表单导入（双块 + 三字段）→ 列绑定 → 工单类型绑定 → 流程定义创建 →
// 草稿 XML（双 userTask + DI）→ 节点×块绑定（kortex:formBinding 草稿扩展）→ 节点分派（kortex:dispatch
// 草稿扩展）→ 表组 → 联合发布 v1 → 发起建单（release_id 钉版）→ 详情按视角断言：
//   START   = 全块全编辑（不查绑定）
//   TASK    = 按任务节点绑定裁剪（可见块 / 可编辑块 / 可编辑字段 / 数据段同步收窄）
//   HISTORY = 全块零编辑
// → 改绑并发 v2 → 新单按 v2、在途单仍按 v1（在途隔离）→ 在途单流转后按 v1 的下一节点绑定裁剪。
//
// 前置全经 API 供给（E2E 惯例）：流程表单三端聚合工作台 UI 已落（R15-5），但运行态任务面（F5 前端）
// 与工单详情聚合页（WB5）为前端挂账批——本 spec 断言面 = 真 HTTP 全链 + 渲染包 wire（后端已交付的
// 唯一运行态出口），缺口登记 e2e/README「已知限制」。
import { expect, test, type APIRequestContext } from "@playwright/test";
import { apiCall, findFlowTask, probeFlowReadiness, tryGet } from "./helpers/flow-api";
import { E2E_RUN_ID, e2eKey } from "./helpers/seed";

/* ---------- 资产键（本次运行唯一；同库重跑零冲突——类型/表/表单均按运行标识派生） ---------- */

const RUN = E2E_RUN_ID.replace(/\D/g, "").slice(-6).padStart(6, "0");
const tableName = `k2_e2e_nr_${RUN}`;
const formKey = `e2e-nr-${E2E_RUN_ID}`;
const defKey = `e2e-nr-flow-${E2E_RUN_ID}`;
const APPROVER = process.env.E2E_SEED_APPROVER ?? "demo-alice";

/** 块键（表单 layout blocks 段 + 节点绑定词表同一出处） */
const BLOCK_APPLY = "block_1"; // 申请信息
const BLOCK_APPROVE = "block_2"; // 审批意见

interface ReleaseResult {
  releaseVersion: number;
  formVersion: number;
  processVersion: number;
  irHash: string;
  manifestHash: string;
  firstPublish: boolean;
  warnings: string[];
}

interface RenderPackage {
  viewMode: "EDIT" | "START" | "TASK" | "HISTORY";
  visibleBlocks?: string[];
  editableBlocks?: string[];
  editablePaths?: string[];
  degraded?: boolean;
  form?: { fields?: Array<{ fieldKey: string }>; blocks?: Array<{ blockKey: string }> };
  data?: { main?: Record<string, unknown> };
}

interface OrderDetailWithPackage {
  businessKey: string;
  status: string;
  formKey: string;
  renderPackage: RenderPackage | null;
}

const fieldRows = [
  {
    fieldKey: "apply_title",
    label: "申请标题",
    dataType: "string",
    widget: "input",
    groupName: BLOCK_APPLY,
    sortNo: 1,
  },
  {
    fieldKey: "apply_count",
    label: "申请数量",
    dataType: "integer",
    widget: "number-input",
    groupName: BLOCK_APPLY,
    sortNo: 2,
  },
  {
    fieldKey: "approval_comment",
    label: "审批意见",
    dataType: "string",
    widget: "input",
    groupName: BLOCK_APPROVE,
    sortNo: 3,
  },
];

/** 双 userTask 流程草稿（start/apply-approve/end + DI 齐备——V1 规则级校验要求，bpmn-js 无 DI 抛错） */
function bpmnOf(key: string, form: string): string {
  return `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" xmlns:kortex="http://kortex.dev/bpmn" id="Defs_${key}" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="${key}" isExecutable="true">
    <bpmn:startEvent id="start">
      <bpmn:extensionElements><kortex:formBinding formKey="${form}" versionPolicy="FOLLOW_LATEST" blocks="${BLOCK_APPLY}"/></bpmn:extensionElements>
      <bpmn:outgoing>f1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="task_apply" name="申请确认">
      <bpmn:extensionElements><kortex:assignee fixedUsers="${APPROVER}"/></bpmn:extensionElements>
      <bpmn:incoming>f1</bpmn:incoming><bpmn:outgoing>f2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:userTask id="task_approve" name="审批">
      <bpmn:extensionElements><kortex:assignee fixedUsers="${APPROVER}"/></bpmn:extensionElements>
      <bpmn:incoming>f2</bpmn:incoming><bpmn:outgoing>f3</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:endEvent id="end"><bpmn:incoming>f3</bpmn:incoming></bpmn:endEvent>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="task_apply"/>
    <bpmn:sequenceFlow id="f2" sourceRef="task_apply" targetRef="task_approve"/>
    <bpmn:sequenceFlow id="f3" sourceRef="task_approve" targetRef="end"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="BPMNDiagram_1">
    <bpmndi:BPMNPlane id="BPMNPlane_1" bpmnElement="${key}">
      <bpmndi:BPMNShape id="S_start" bpmnElement="start"><dc:Bounds x="100" y="20" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="S_apply" bpmnElement="task_apply"><dc:Bounds x="180" y="10" width="100" height="60"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="S_approve" bpmnElement="task_approve"><dc:Bounds x="320" y="10" width="100" height="60"/></bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="S_end" bpmnElement="end"><dc:Bounds x="460" y="20" width="36" height="36"/></bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="E1" bpmnElement="f1"><di:waypoint x="136" y="38"/><di:waypoint x="180" y="38"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="E2" bpmnElement="f2"><di:waypoint x="280" y="38"/><di:waypoint x="320" y="38"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="E3" bpmnElement="f3"><di:waypoint x="420" y="38"/><di:waypoint x="460" y="38"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;
}

/** 建表（真 DDL 通道三步：generate → approve → execute；已 ACTIVE 复用） */
async function ensureTable(request: APIRequestContext): Promise<void> {
  const existing = await tryGet<{ status: string }>(request, `/tables/${tableName}`);
  if (existing?.status === "ACTIVE") return;
  await apiCall(request, "POST", "/tables", {
    idempotencyKey: e2eKey("nr-table"),
    data: {
      tableName,
      displayName: "R15-6 节点渲染表",
      role: "MAIN",
      columns: [
        // business_key = 成员表建模强制链接列（DynamicTableGateway requireLinkColumn 口径）
        { columnName: "business_key", columnType: "varchar", length: 64, nullable: false },
        { columnName: "apply_title", columnType: "varchar", length: 128, nullable: true },
        { columnName: "apply_count", columnType: "int", nullable: true },
        { columnName: "approval_comment", columnType: "varchar", length: 512, nullable: true },
      ],
    },
    tolerate: [40926],
  });
  const plan = await apiCall<{ planId: number }>(request, "POST", "/schema-plans/generate", {
    idempotencyKey: e2eKey("nr-plan"),
    data: { tableName },
  });
  await apiCall(request, "POST", `/schema-plans/${plan.planId}/approve`);
  const executed = await apiCall<{ status: string }>(
    request,
    "POST",
    `/schema-plans/${plan.planId}/execute`,
    {
      idempotencyKey: e2eKey("nr-plan-exec"),
    },
  );
  expect(executed.status, "DDL 执行未成功").toBe("SUCCESS");
}

/**
 * 工单类型分配（AABBCC 六位码）：绑定守卫 42202 拒「已被其他表单绑定」，故按运行标识起序试配，
 * 命中可用码即绑定成功返回。根码 AA0000 / 二级码 AA0200（与全链 spec 的窗口码错开避免互斥）。
 */
async function bindWoType(request: APIRequestContext): Promise<{ root: string; child: string }> {
  const start = Number(RUN.slice(0, 2));
  for (let i = 0; i < 30; i += 1) {
    const aa = String(((start + i) % 90) + 10).slice(-2);
    const root = `${aa}0000`;
    const child = `${aa}0200`;
    await apiCall(request, "POST", "/wo-types", {
      idempotencyKey: e2eKey(`nr-wotype-${aa}`),
      data: {
        typeCode: root,
        name: `R15-6 根类型 ${aa}`,
        parentCode: null,
        prefix: null,
        sortNo: 0,
      },
      tolerate: [42236],
    });
    await apiCall(request, "POST", "/wo-types", {
      idempotencyKey: e2eKey(`nr-wotype-child-${aa}`),
      data: {
        typeCode: child,
        name: `R15-6 业务类型 ${aa}`,
        parentCode: root,
        prefix: `N${aa}`,
        sortNo: 0,
      },
      tolerate: [42236],
    });
    // 绑定守卫（已被其他表单绑定 = 42202/40422）由 tolerate 消化，命中与否以读回为准
    await apiCall<unknown>(request, "PUT", `/forms/${formKey}/binding`, {
      data: { woTypeCode: child },
      tolerate: [42202, 40422],
    });
    const def = await tryGet<{ woTypeCode?: string | null }>(request, `/forms/${formKey}`);
    if (def?.woTypeCode === child) return { root, child };
  }
  throw new Error("工单类型分配失败：30 个候选码均被其他表单占用");
}

/** 表单草稿（导入快照 → 列绑定 → 工单类型）：块目录随 layout 段冻结，字段块归属 = groupName */
async function ensureForm(request: APIRequestContext): Promise<void> {
  await apiCall(request, "POST", "/forms/import", {
    idempotencyKey: e2eKey("nr-form"),
    data: {
      formKey,
      version: 0,
      name: "R15-6 节点渲染表单",
      fields: fieldRows,
      layout: {
        blocks: [
          { blockKey: BLOCK_APPLY, title: "申请信息", sortNo: 1 },
          { blockKey: BLOCK_APPROVE, title: "审批意见", sortNo: 2 },
        ],
      },
    },
  });
  await apiCall(request, "PUT", `/forms/${formKey}/bindings`, {
    data: {
      bindings: fieldRows.map((field) => ({
        fieldKey: field.fieldKey,
        tableName,
        columnName: field.fieldKey,
      })),
    },
  });
  await bindWoType(request);
}

/** 流程侧资产：定义 → 草稿 XML → 节点×块绑定 → 节点分派 → 表组 */
async function ensureProcessAssets(
  request: APIRequestContext,
  bindings: BindingSpec[],
): Promise<void> {
  await apiCall(request, "PUT", `/flow-forms/${formKey}/process`, {
    data: { processDefKey: defKey, name: "R15-6 节点渲染流程", createIfAbsent: true },
  });
  const saved = await apiCall<{ draftVersionNo: number }>(
    request,
    "PUT",
    `/process-definitions/${defKey}/draft`,
    {
      data: { bpmnXml: bpmnOf(defKey, formKey), draftVersionNo: 0 },
    },
  );
  let draftVersion = saved.draftVersionNo;
  const savedBindings = await apiCall<unknown>(
    request,
    "PUT",
    `/flow-forms/${formKey}/node-bindings`,
    {
      data: { versionNo: draftVersion, bindings: bindings.map(toWireBinding) },
    },
  );
  expect(Array.isArray(savedBindings), "节点绑定保存应返回投影数组").toBe(true);
  // 每次扩展族合并写落一次草稿版本（CAS 前进一）——分派保存携带新版本号
  draftVersion += 1;
  await apiCall(request, "PUT", `/flow-forms/${formKey}/node-dispatchers`, {
    data: {
      versionNo: draftVersion,
      nodes: ["task_apply", "task_approve"].map((nodeKey) => ({
        nodeKey,
        steps: [
          {
            dispatcher: "PERSON",
            op: "REPLACE",
            runIf: "ALWAYS",
            config: { usernames: [APPROVER] },
          },
        ],
        enabled: true,
      })),
    },
  });
  await apiCall(request, "PUT", `/flow-forms/${formKey}/table-group`, {
    data: { versionNo: 0, tables: [{ tableName, role: "MAIN" }] },
  });
}

type WoDispatchRef = { ruleKey: string; ruleVersion: number };

async function readWorkOrderRule(request: APIRequestContext, version: number) {
  return (
    await apiCall<{ woDispatchRef?: WoDispatchRef }>(
      request,
      "GET",
      `/flow-forms/${formKey}/releases/${version}`,
    )
  ).woDispatchRef;
}

async function completeApproval(request: APIRequestContext, businessKey: string) {
  for (const nodeKey of ["task_apply", "task_approve"]) {
    const task = await findFlowTask(request, APPROVER, businessKey);
    expect(task.nodeKey).toBe(nodeKey);
    await apiCall(request, "POST", `/flow/tasks/${task.taskId}/complete`, {
      data: { vote: "APPROVE", comment: "同意" },
      actor: APPROVER,
      idempotencyKey: e2eKey(`nr-complete-${task.taskId}`),
    });
  }
}

interface BindingSpec {
  nodeKey: string;
  blockKey: string;
}

function toWireBinding(binding: BindingSpec) {
  return {
    nodeKey: binding.nodeKey,
    nodeType: "userTask",
    blocks: [{ blockKey: binding.blockKey, mode: "EDIT" }],
  };
}

/** 改绑（v2 用）：读当前草稿版本再全量替换绑定集 */
async function rebind(request: APIRequestContext, bindings: BindingSpec[]): Promise<void> {
  const aggregate = await apiCall<{ processDraftVersionNo: number }>(
    request,
    "GET",
    `/flow-forms/${formKey}`,
  );
  await apiCall(request, "PUT", `/flow-forms/${formKey}/node-bindings`, {
    data: { versionNo: aggregate.processDraftVersionNo, bindings: bindings.map(toWireBinding) },
  });
}

/** 发起建单（审批绑定生效 = PENDING_APPROVAL；引擎停靠同步写任务行） */
async function launch(request: APIRequestContext, title: string, count = 2): Promise<string> {
  const result = await apiCall<{ businessKey: string; status: string }>(
    request,
    "POST",
    "/form-data",
    {
      idempotencyKey: e2eKey("nr-launch"),
      data: {
        formKey,
        title,
        payload: { main: { apply_title: title, apply_count: count } },
      },
    },
  );
  expect(result.status, "审批绑定未生效（联合发布的 approvalKey 未落地？）").toBe(
    "PENDING_APPROVAL",
  );
  return result.businessKey;
}

/** 详情渲染包（视角 + 任务锚） */
async function detail(
  request: APIRequestContext,
  businessKey: string,
  query = "",
  actor = APPROVER,
): Promise<OrderDetailWithPackage> {
  return apiCall<OrderDetailWithPackage>(request, "GET", `/form-data/${businessKey}${query}`, {
    actor,
  });
}

const V1_BINDINGS: BindingSpec[] = [
  { nodeKey: "task_apply", blockKey: BLOCK_APPLY },
  { nodeKey: "task_approve", blockKey: BLOCK_APPROVE },
];

/** v2 改绑：两节点块对调（在途隔离断言的行为差） */
const V2_BINDINGS: BindingSpec[] = [
  { nodeKey: "task_apply", blockKey: BLOCK_APPROVE },
  { nodeKey: "task_approve", blockKey: BLOCK_APPLY },
];

test.describe.serial("R15-6 运行态按节点渲染：钉版 + 视图解析 + 渲染包裁剪 + 在途隔离", () => {
  let releaseV1: ReleaseResult;
  let orderV1: string; // v1 发起、全程在途（在途隔离断言主体）
  let orderV2: string; // v2 发布后发起

  test.beforeAll(async ({ request }) => {
    await probeFlowReadiness(request);
    await ensureTable(request);
    await ensureForm(request);
    await ensureProcessAssets(request, V1_BINDINGS);
  });

  test("① 步骤⑥保存工单分派，联合发布 v1 锁定规则", async ({ page, request }) => {
    await page.goto(`/design/flow-forms/${formKey}?step=6`);
    await page.getByRole("tab", { name: "工单分派" }).click();
    await page.getByRole("button", { name: /添加分派步骤/ }).click();
    await page.getByRole("combobox", { name: "分派器" }).selectOption("person");
    await page.getByRole("textbox", { name: "person.usernames" }).fill("demo-bob");
    await page
      .getByRole("textbox", { name: "触发条件" })
      .fill("function evaluate(ctx) { return ctx.apply_count === 2; }");
    const saving = page.waitForResponse(
      (response) =>
        response.request().method() === "PUT" && response.url().endsWith("/work-order-dispatch"),
    );
    await page.getByRole("button", { name: "保存工单分派" }).click();
    expect((await saving).status()).toBe(200);

    releaseV1 = await apiCall<ReleaseResult>(request, "POST", `/flow-forms/${formKey}/publish`, {
      idempotencyKey: e2eKey("nr-release-v1"),
    });
    expect(await readWorkOrderRule(request, 1)).toMatchObject({
      ruleKey: expect.stringMatching(/^ff-wo:/),
      ruleVersion: 1,
    });
    expect(releaseV1.firstPublish).toBe(true);
    expect(releaseV1.formVersion).toBeGreaterThanOrEqual(1);
    expect(releaseV1.processVersion).toBeGreaterThanOrEqual(1);
    expect(releaseV1.releaseVersion).toBe(1);
    expect(releaseV1.manifestHash, "manifest 哈希为空（不可变性锚缺失）").not.toBe("");
    const def = await tryGet<{ status: string }>(request, `/forms/${formKey}`);
    expect(def?.status, "联合发布后表单状态未转 PUBLISHED").toBe("PUBLISHED");
    // 台账读面（§8.3 INSERT-only）：release_version 倒序、latest = max
    const history = await apiCall<{ items: Array<{ releaseVersion: number }> }>(
      request,
      "GET",
      `/flow-forms/${formKey}/releases?page=1&size=20`,
    );
    expect(history.items.map((row) => row.releaseVersion)).toEqual([1]);
  });

  test("② START 视角全块全编辑，TASK 视角按首节点绑定裁剪（节点差异）", async ({ request }) => {
    orderV1 = await launch(request, "R15-6 在途单");
    // START = 发起向导态：全块 + 全编辑，不查节点绑定
    const startPkg = (await detail(request, orderV1, "?viewMode=START")).renderPackage;
    expect(startPkg, "START 视角渲染包缺失").not.toBeNull();
    expect(startPkg!.viewMode).toBe("START");
    expect(startPkg!.visibleBlocks).toEqual([BLOCK_APPLY, BLOCK_APPROVE]);
    expect(startPkg!.editableBlocks).toEqual([BLOCK_APPLY, BLOCK_APPROVE]);
    expect(startPkg!.editablePaths).toEqual(["apply_title", "apply_count", "approval_comment"]);

    // TASK = 待办任务办理态：按 taskId → 节点绑定裁剪（task_apply 只挂申请块）
    const task = await findFlowTask(request, APPROVER, orderV1);
    expect(task.nodeKey).toBe("task_apply");
    const taskPkg = (await detail(request, orderV1, `?viewMode=TASK&taskId=${task.taskId}`))
      .renderPackage;
    expect(taskPkg, "TASK 视角渲染包缺失").not.toBeNull();
    expect(taskPkg!.degraded, "节点视图解析降级（绑定链断裂？）").toBe(false);
    expect(taskPkg!.visibleBlocks).toEqual([BLOCK_APPLY]);
    expect(taskPkg!.editableBlocks).toEqual([BLOCK_APPLY]);
    expect(taskPkg!.editablePaths, "可编辑字段应由可编辑块展开").toEqual([
      "apply_title",
      "apply_count",
    ]);
    // 结构段与数据段同步收窄：审批块字段/数据不下发
    expect(taskPkg!.form?.fields?.map((field) => field.fieldKey)).toEqual([
      "apply_title",
      "apply_count",
    ]);
    expect(taskPkg!.form?.blocks?.map((block) => block.blockKey)).toEqual([BLOCK_APPLY]);
    expect(Object.keys(taskPkg!.data?.main ?? {}).sort()).toEqual(["apply_count", "apply_title"]);
  });

  test("③ 在途隔离：v2 改绑后新单按 v2、在途单仍按 v1", async ({ request }) => {
    await rebind(request, V2_BINDINGS);
    const { versionNo } = await apiCall<{ versionNo: number }>(request, "GET", `/forms/${formKey}`);
    await apiCall(request, "PUT", `/flow-forms/${formKey}/work-order-dispatch`, {
      data: {
        versionNo,
        spec: {
          steps: [
            {
              dispatcher: "person",
              op: "REPLACE",
              runIf: "ALWAYS",
              config: { usernames: [APPROVER] },
            },
          ],
          condition: { op: "eq", var: "apply_count", value: 2 },
        },
      },
    });
    const releaseV2 = await apiCall<ReleaseResult>(
      request,
      "POST",
      `/flow-forms/${formKey}/publish`,
      {
        idempotencyKey: e2eKey("nr-release-v2"),
      },
    );
    expect(releaseV2.releaseVersion).toBe(2);
    expect(releaseV2.firstPublish).toBe(false);
    expect(
      releaseV2.processVersion,
      "绑定改动作未进流程草稿（processVersion 未前进）——v2 与 v1 无行为差",
    ).toBeGreaterThan(releaseV1.processVersion);

    orderV2 = await launch(request, "R15-6 v2 单");
    const taskV2 = await findFlowTask(request, APPROVER, orderV2);
    const v2Pkg = (await detail(request, orderV2, `?viewMode=TASK&taskId=${taskV2.taskId}`))
      .renderPackage;
    expect(v2Pkg!.visibleBlocks, "v2 新单未按新绑定裁剪").toEqual([BLOCK_APPROVE]);
    expect(v2Pkg!.editablePaths).toEqual(["approval_comment"]);

    // 在途单（v1 钉版）：同一节点视角必须仍是 v1 绑定
    const taskV1 = await findFlowTask(request, APPROVER, orderV1);
    const v1Pkg = (await detail(request, orderV1, `?viewMode=TASK&taskId=${taskV1.taskId}`))
      .renderPackage;
    expect(v1Pkg!.visibleBlocks, "在途单被新发版扰动（release 钉版失效）").toEqual([BLOCK_APPLY]);
    expect(v1Pkg!.editablePaths).toEqual(["apply_title", "apply_count"]);
  });

  test("④ 在途单流转后按 v1 的下一节点绑定裁剪，HISTORY 视角全块零编辑", async ({ request }) => {
    const task = await findFlowTask(request, APPROVER, orderV1);
    await apiCall(request, "POST", `/flow/tasks/${task.taskId}/complete`, {
      data: { vote: "APPROVE", comment: "同意，转下一节点" },
      actor: APPROVER,
      idempotencyKey: e2eKey(`nr-complete-${task.taskId}`),
    });
    const next = await findFlowTask(request, APPROVER, orderV1);
    expect(next.nodeKey, "审批通过后未流转到 task_approve").toBe("task_approve");
    const nextPkg = (await detail(request, orderV1, `?viewMode=TASK&taskId=${next.taskId}`))
      .renderPackage;
    expect(nextPkg!.visibleBlocks, "下一节点未按 v1 绑定裁剪（结构版本未随钉版走）").toEqual([
      BLOCK_APPROVE,
    ]);
    expect(nextPkg!.editablePaths).toEqual(["approval_comment"]);

    // HISTORY = 历史快照读：只读面上不放开任何可编辑项（可见块不裁剪——前端回落快照块目录）
    const historyPkg = (await detail(request, orderV1, "?viewMode=HISTORY")).renderPackage;
    expect(historyPkg!.viewMode).toBe("HISTORY");
    expect(historyPkg!.editableBlocks ?? []).toEqual([]);
    expect(historyPkg!.editablePaths).toEqual([]);
  });

  test("⑤ 审批后的工单分派使用建单时的规则，条件未命中或清除不套用旧规则", async ({ request }) => {
    const v1 = (await readWorkOrderRule(request, 1))!;
    const v2 = (await readWorkOrderRule(request, 2))!;
    expect(v2).toMatchObject({ ruleKey: v1.ruleKey, ruleVersion: v1.ruleVersion + 1 });

    const low = await launch(request, "R15-6 条件不命中", 1);
    const { versionNo } = await apiCall<{ versionNo: number }>(request, "GET", `/forms/${formKey}`);
    await apiCall(request, "PUT", `/flow-forms/${formKey}/work-order-dispatch`, {
      data: { versionNo, spec: null },
    });
    const v3 = await apiCall<ReleaseResult>(request, "POST", `/flow-forms/${formKey}/publish`, {
      idempotencyKey: e2eKey("nr-release-v3"),
    });
    expect(v3.irHash).not.toBe("");
    expect(await readWorkOrderRule(request, v3.releaseVersion)).toBeFalsy();
    const cleared = await launch(request, "R15-6 清除后的新单");

    const task = await findFlowTask(request, APPROVER, orderV1);
    await apiCall(request, "POST", `/flow/tasks/${task.taskId}/complete`, {
      data: { vote: "APPROVE", comment: "同意" },
      actor: APPROVER,
      idempotencyKey: e2eKey(`nr-complete-${task.taskId}`),
    });
    for (const order of [orderV2, low, cleared]) await completeApproval(request, order);

    const outcome = (businessKey: string) =>
      apiCall<{ status: string; order: { handlerActor?: string } }>(
        request,
        "GET",
        `/form-data/${businessKey}`,
      );
    for (const [order, handlerActor] of [
      [orderV1, "demo-bob"],
      [orderV2, APPROVER],
    ] as const) {
      await expect
        .poll(() => outcome(order))
        .toMatchObject({ status: "PENDING_ACCEPT", order: { handlerActor } });
    }
    for (const order of [low, cleared]) {
      const submitted = await outcome(order);
      expect(submitted.status).toBe("PENDING_DISPATCH");
      expect(submitted.order.handlerActor).toBeFalsy();
    }
  });
});
