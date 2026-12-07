// 七步工作台组件测试（R15 §11.2/§11.3——stubFetch 只桩 fetch 层）。
// 覆盖：readiness 硬锁推导（步条锁定 + current 自动定位）/ 步②保存载荷形态 + 40902 CAS 横幅 /
// 步⑤矩阵三态循环 + PUT node-bindings 载荷 + 40980 CAS 横幅 / 「按节点预览」跳独立页路由（§11.5 拆页）。
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../../test/render-with-router";
import { FlowFormWorkbench } from "./index";
import type { FlowFormDetail } from "../api";
import type { ReadinessStep } from "../session";

// ---- 桩件 ----

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});
const conflict = (code: number) => ({
  status: 409,
  body: { code, message: "conflict", traceId: "t" },
});

const readiness = (...flags: boolean[]): ReadinessStep[] =>
  flags.map((ready, index) => ({
    step: String(index + 1),
    ready,
    reason: ready ? "" : `步骤${index + 1}未就绪`,
  }));

const detail = (readinessFlags: boolean[]) => ({
  summary: {
    formKey: "device-change",
    name: "设备异动申请",
    woTypeCode: "010204",
    processDefKey: "device-apply-flow",
    status: "DRAFT",
    latestReleaseVersion: null,
    updatedAt: "2026-11-14T10:00:00Z",
  },
  tableGroup: {
    tables: [
      {
        tableName: "kx_work_order",
        role: "MAIN",
        parentTableName: null,
        joinColumn: null,
        displayName: "工单主表",
        sortNo: 0,
        structureVersion: 2,
        status: "ACTIVE",
        ownerFormKey: null,
      },
    ],
    versionNo: 3,
  },
  blocks: [
    { blockKey: "basic", title: "基本信息", sortNo: 0 },
    { blockKey: "detail", title: "明细", sortNo: 1 },
  ],
  processDraft: "<bpmn/>",
  processDraftVersionNo: 3,
  nodeBindings: [
    { nodeKey: "start", nodeName: "开始", nodeType: "startEvent", blocks: [] },
    { nodeKey: "task-apply", nodeName: "填写申请", nodeType: "userTask", blocks: [] },
    { nodeKey: "task-review", nodeName: "审核", nodeType: "userTask", blocks: [] },
  ],
  nodeDispatchers: [],
  readiness: readiness(...readinessFlags),
});

const tableEntries = {
  items: [
    {
      tableName: "kx_work_order",
      displayName: "工单主表",
      status: "ACTIVE",
      role: "MAIN",
      platform: true,
      currentStructureVersion: 2,
      ownerFormKey: null,
      driftStatus: "NOT_CHECKED",
      pendingPlanNo: null,
    },
    {
      tableName: "wo_alarm_record",
      displayName: "告警扩展记录",
      status: "ACTIVE",
      role: "MAIN",
      platform: false,
      currentStructureVersion: 1,
      ownerFormKey: null,
      driftStatus: "NOT_CHECKED",
      pendingPlanNo: null,
    },
  ],
  page: 1,
  size: 200,
  total: 2,
  totalPages: 1,
};

const tableDef = (tableName: string) => ({
  tableName,
  displayName: tableName,
  status: "ACTIVE",
  role: "MAIN",
  platform: false,
  currentStructureVersion: 1,
  ownerFormKey: null,
  driftStatus: "NOT_CHECKED",
  columns: [
    { columnName: "business_key", columnType: "varchar", nullable: false },
    { columnName: "alarm_no", columnType: "varchar", nullable: true },
  ],
  indexes: [],
  version: 0,
});

let stub: ReturnType<typeof stubFetch>;

function mountWorkbench(
  flags: boolean[],
  initialPath = "/design/flow-forms/device-change",
  getDetail: () => FlowFormDetail = () => detail(flags),
) {
  stub.on("GET", /\/api\/flow-forms\/device-change\/table-group$/, () => envelope({ tables: [] }));
  stub.on("GET", /\/api\/flow-forms\/device-change$/, () => envelope(getDetail()));
  stub.on("GET", /\/api\/tables\/wo_alarm_record$/, () => envelope(tableDef("wo_alarm_record")));
  stub.on("GET", /\/api\/tables/, () => envelope(tableEntries));
  stub.on("GET", /\/api\/forms\/device-change\/fields$/, () => envelope([]));
  stub.on("GET", /\/api\/dispatch-dispatchers$/, () =>
    envelope([
      {
        typeKey: "org",
        title: "组织子树圈人",
        family: "GENERATING",
        enabled: true,
        supportedRoles: ["HANDLER"],
        supportedOps: ["REPLACE", "UNION", "INTERSECT"],
        inputVarCount: 1,
        referencedRules: 0,
      },
      {
        typeKey: "person",
        title: "直接指定人",
        family: "GENERATING",
        enabled: true,
        supportedRoles: ["HANDLER"],
        supportedOps: ["REPLACE", "UNION"],
        inputVarCount: 1,
        referencedRules: 0,
      },
    ]),
  );
  stub.on("GET", /\/api\/dispatch-dispatchers\/org$/, () =>
    envelope({
      typeKey: "org",
      title: "组织子树圈人",
      family: "GENERATING",
      enabled: true,
      supportedRoles: ["HANDLER"],
      supportedOps: ["REPLACE", "UNION", "INTERSECT"],
      inputVars: [],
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
    }),
  );
  stub.on("GET", /\/api\/dispatch-dispatchers\/person$/, () =>
    envelope({
      typeKey: "person",
      title: "直接指定人",
      family: "GENERATING",
      enabled: true,
      supportedRoles: ["HANDLER"],
      supportedOps: ["REPLACE", "UNION"],
      inputVars: [],
      configSchema: {
        type: "object",
        title: "直接指定人",
        properties: {
          usernames: {
            type: "array",
            title: "指定人员",
            items: { type: "string" },
            "x-keyCatalog": "PERSON",
          },
        },
      },
      mappableKeys: ["usernames"],
      referencedRules: [],
      recentDecisions7d: 0,
    }),
  );
  return renderWithRouter({
    initialPath,
    mounts: {
      "/design/flow-forms/$formKey": <FlowFormWorkbench formKey="device-change" />,
      "/design/flow-forms/$formKey/preview": <div>PREVIEW_PAGE_STUB</div>,
    },
  });
}

describe("流程表单七步工作台", () => {
  afterEach(() => {
    stub.restore();
  });

  it("readiness 硬锁：未就绪后续步渲染 locked（disabled），current 自动定位首个未就绪步", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, true, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getAllByText("第 3 步 · 表单块").length).toBeGreaterThan(0);
    });
    const step7 = screen.getByText("校验与发布").closest("button") as HTMLButtonElement;
    expect(step7.disabled).toBe(true);
    const step2 = screen.getByText("表组与关系").closest("button") as HTMLButtonElement;
    expect(step2.disabled).toBe(false);
    // 已就绪步可回看（步① done 态渲染且可点击）
    const step1 = screen.getByText("表结构").closest("button") as HTMLButtonElement;
    expect(step1.disabled).toBe(false);
  });

  it("步②保存表组：PUT 载荷（主表 + 子表 join + versionNo）形态断言，成功回显 toast", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, false, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("wo_alarm_record")).toBeTruthy();
    });
    // 添加子表：可选表行点「添加子表」→ 对话框选 join 列（默认 business_key）→ 创建
    fireEvent.click(screen.getByRole("button", { name: "添加子表" }));
    await waitFor(() => {
      expect(screen.getByLabelText("选择 join 列（与父表 business_key 相容）")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      expect(screen.getAllByText("子表").length).toBeGreaterThan(0);
    });
    let saved = false;
    stub.on("PUT", /\/api\/flow-forms\/device-change\/table-group$/, () => {
      saved = true;
      return envelope({
        tables: [
          {
            tableName: "kx_work_order",
            role: "MAIN",
            parentTableName: null,
            joinColumn: null,
            displayName: "工单主表",
            sortNo: 0,
            structureVersion: 2,
            status: "ACTIVE",
            ownerFormKey: null,
          },
          {
            tableName: "wo_alarm_record",
            role: "SUB",
            parentTableName: "kx_work_order",
            joinColumn: "business_key",
            displayName: null,
            sortNo: 1,
            structureVersion: 1,
            status: "ACTIVE",
            ownerFormKey: null,
          },
        ],
      });
    });
    fireEvent.click(screen.getByRole("button", { name: "保存表组" }));
    await waitFor(() => {
      expect(saved).toBe(true);
    });
    // openapi-fetch 0.17 经 Request 对象调 fetch——载荷断言走 stub.calls 记录（C8 实证口径）
    // versionNo = 详情出参（fixture 3）——CAS 期望值源修复回归：不再本地从 0 起
    const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/table-group"));
    expect(put?.body).toMatchObject({
      versionNo: 3,
      tables: [
        { tableName: "kx_work_order", role: "MAIN", parentTableName: null, joinColumn: null },
        {
          tableName: "wo_alarm_record",
          role: "SUB",
          parentTableName: "kx_work_order",
          joinColumn: "business_key",
        },
      ],
    });
  });

  it("步④解绑→绑定/创建拆分：已绑态收起表单只留解绑出口，解绑后表单回归（坏键/已删过滤，创建坏键即拒）", async () => {
    await initLocale();
    stub = stubFetch();
    // 可变 detail 桩（首匹配优先——先于 mountWorkbench 注册；解绑后翻转为未绑投影）
    let currentDetail: FlowFormDetail = detail([true, true, true, false, false, false, false]);
    stub.on("GET", /\/api\/flow-forms\/device-change$/, () => envelope(currentDetail));
    // 定义清单桩（含 DELETED 与 CJK 坏键——下拉过滤口径回归钉）
    stub.on("GET", /\/api\/process-definitions\?/, () =>
      envelope({
        items: [
          {
            defKey: "flow-alpha",
            name: "流程A",
            categoryKey: null,
            description: null,
            status: "PUBLISHED",
            source: "CUSTOM",
            latestVersion: 1,
          },
          {
            defKey: "测试流程",
            name: "坏键定义",
            categoryKey: null,
            description: null,
            status: "EDITING",
            source: "CUSTOM",
            latestVersion: 0,
          },
          {
            defKey: "flow-gone",
            name: "已删定义",
            categoryKey: null,
            description: null,
            status: "DELETED",
            source: "CUSTOM",
            latestVersion: 0,
          },
        ],
        page: 1,
        size: 200,
        total: 3,
        totalPages: 1,
      }),
    );
    stub.on("PUT", /\/api\/flow-forms\/device-change\/process$/, () =>
      envelope({
        formKey: "device-change",
        processDefKey: "flow-alpha",
        name: null,
        processVersion: null,
        status: "EDITING",
      }),
    );
    stub.on("DELETE", /\/api\/flow-forms\/device-change\/process$/, () => ({
      status: 200,
      body: { code: 0, message: "OK", data: null, traceId: "t" },
    }));
    mountWorkbench([true, true, true, false, false, false, false]);
    // 已绑状态标签（回归钉：此前误用「尚未绑定流程定义」渲染已绑键——2026-11-25 走查）
    await waitFor(() => {
      expect(screen.getAllByText("已绑定流程定义").length).toBeGreaterThan(0);
    });
    // 已绑态：绑定表单收起（1:1 守卫下必然 42201——2026-11-26 死局修复），只留解绑出口
    expect(screen.getByRole("button", { name: "解绑" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "绑定流程" })).toBeNull();
    // 解绑 → DELETE 端点；预置未绑投影供明细失效重取（wire null 键缺席口径——键省略非 null）
    const base = detail([true, true, true, false, false, false, false]);
    const { processDefKey: _omitted, ...summaryRest } = base.summary;
    currentDetail = { ...base, summary: summaryRest };
    fireEvent.click(screen.getByRole("button", { name: "解绑" }));
    await waitFor(() => {
      expect(stub.calls.some((c) => c.method === "DELETE" && c.url.includes("/process"))).toBe(
        true,
      );
    });
    // 未绑态：绑定/创建表单回归
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "绑定流程" })).toBeTruthy();
    });
    // 下拉过滤：合法键在选、CJK 坏键与 DELETED 不在（坏键绑定 = 画布死局；先等清单查询 settle）
    await waitFor(() => {
      const select = screen.getByLabelText("流程定义键") as HTMLSelectElement;
      const optionTexts = [...select.options].map((o) => o.text);
      expect(optionTexts.some((txt) => txt.includes("flow-alpha"))).toBe(true);
    });
    const select = screen.getByLabelText("流程定义键") as HTMLSelectElement;
    const optionTexts = [...select.options].map((o) => o.text);
    expect(optionTexts.some((txt) => txt.includes("测试流程"))).toBe(false);
    expect(optionTexts.some((txt) => txt.includes("flow-gone"))).toBe(false);
    // 绑定载荷：createIfAbsent=false + name null（创建语义只在「新建流程」模式）
    fireEvent.change(select, { target: { value: "flow-alpha" } });
    fireEvent.click(screen.getByRole("button", { name: "绑定流程" }));
    await waitFor(() => {
      const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/process"));
      expect(put?.body).toMatchObject({
        processDefKey: "flow-alpha",
        name: null,
        createIfAbsent: false,
      });
    });
    // 切「新建流程」：坏键创建钮禁用（前端同门校验）；合法键 → createIfAbsent=true 载荷
    fireEvent.click(screen.getByRole("radio", { name: "新建流程" }));
    const keyInput = screen.getByLabelText("流程定义键") as HTMLInputElement;
    fireEvent.change(keyInput, { target: { value: "测试流程" } });
    expect((screen.getByRole("button", { name: "创建流程" }) as HTMLButtonElement).disabled).toBe(
      true,
    );
    fireEvent.change(keyInput, { target: { value: "flow-beta" } });
    fireEvent.change(screen.getByLabelText("定义名称"), { target: { value: "流程B" } });
    fireEvent.click(screen.getByRole("button", { name: "创建流程" }));
    await waitFor(() => {
      const puts = stub.calls.filter((c) => c.method === "PUT" && c.url.includes("/process"));
      expect(puts.length).toBe(2);
      expect(puts[1]?.body).toMatchObject({
        processDefKey: "flow-beta",
        name: "流程B",
        createIfAbsent: true,
      });
    });
  });

  it("步②CAS 失配 40902 → 冲突横幅 + 刷新入口", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, false, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("保存表组")).toBeTruthy();
    });
    stub.on("PUT", /\/api\/flow-forms\/device-change\/table-group$/, () => conflict(40902));
    fireEvent.click(screen.getByRole("button", { name: "保存表组" }));
    await waitFor(() => {
      expect(screen.getByText("表组草稿已被他处修改，请刷新重试（40902）")).toBeTruthy();
    });
    // 冲突横幅刷新入口 + 可选表面板头常驻刷新位（两处并存取全集断言）
    expect(screen.getAllByText("刷新").length).toBeGreaterThan(0);
  });

  it("步②可选表 ownerFormKey 缺席键归一：wire 省略空值不误判占用 + 新建表入口常驻", async () => {
    // 后端 explicitNulls=false 省略空值字段——无主表 ownerFormKey 键整个缺席（≠ null）。
    // 回归钉：2026-11-25 走查，ACTIVE 无主 wo_table_1 可用却报「无可用表」（严格 === null 滤出）
    await initLocale();
    stub = stubFetch();
    // 先注册本用例的表清单桩（stub 先登记者先命中，压过 mountWorkbench 缺省桩）
    stub.on("GET", /\/api\/tables/, () =>
      envelope({
        items: [
          {
            tableName: "wo_table_1",
            displayName: "表1",
            status: "ACTIVE",
            role: "MAIN",
            platform: false,
            currentStructureVersion: 1,
            driftStatus: "CONSISTENT",
            // ownerFormKey 缺席——真实后端 wire 形态
          },
          {
            tableName: "wo_taken",
            displayName: "被占表",
            status: "ACTIVE",
            role: "MAIN",
            platform: false,
            currentStructureVersion: 1,
            ownerFormKey: "another-form",
            driftStatus: "CONSISTENT",
          },
        ],
        page: 1,
        size: 200,
        total: 2,
        totalPages: 1,
      }),
    );
    mountWorkbench([true, false, false, false, false, false, false]);
    // 无主表进可选表（缺席键视同无主）——行渲染操作钮（草稿已有主表 → 设为主表置灰属正常）
    await waitFor(() => {
      expect(screen.getByText("wo_table_1")).toBeTruthy();
    });
    expect(screen.getByRole("button", { name: "设为主表" })).toBeTruthy();
    expect((screen.getByRole("button", { name: "添加子表" }) as HTMLButtonElement).disabled).toBe(
      false,
    );
    // 他族占用表呈现锁定提示（非空 owner 照常禁选）
    expect(screen.getByText("已被 another-form 占用（发布锁定）")).toBeTruthy();
    const lockedRow = screen.getByText("wo_taken").closest("div") as HTMLElement;
    // 锁定行不渲染操作按钮（设为主表/添加子表 仅非锁定行出现）
    expect(lockedRow.querySelector("button")).toBeNull();
    // 面板头操作位：「刷新」+「新建表」常驻（空态死路兜底——跳 /design/tables/new）
    expect(screen.getByRole("button", { name: "刷新" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "新建表" })).toBeTruthy();
  });

  it("步⑤矩阵：单元格三态循环 + PUT node-bindings 全量载荷 + 40980 CAS 横幅", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench([true, true, true, true, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("基本信息")).toBeTruthy();
    });
    const cell = screen.getByRole("button", { name: "基本信息 × 填写申请 绑定模式" });
    // — → 展示
    fireEvent.click(cell);
    expect(screen.getByRole("button", { name: "基本信息 × 填写申请 绑定模式" }).textContent).toBe(
      "展示",
    );
    let saved = false;
    let putCount = 0;
    stub.on("PUT", /\/api\/flow-forms\/device-change\/node-bindings$/, () => {
      putCount += 1;
      if (putCount === 1) {
        saved = true;
        return envelope([
          {
            nodeKey: "task-apply",
            nodeName: "填写申请",
            nodeType: "userTask",
            blocks: [{ blockKey: "basic", mode: "VIEW" }],
          },
          { nodeKey: "task-review", nodeName: "审核", nodeType: "userTask", blocks: [] },
        ]);
      }
      // 第二次保存遇 40980 → 冲突横幅（stub 路由先登记者先命中——单处理器按次序分支）
      return conflict(40980);
    });
    fireEvent.click(screen.getByRole("button", { name: "保存绑定" }));
    await waitFor(() => {
      expect(saved).toBe(true);
    });
    const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/node-bindings"));
    expect(put?.body).toMatchObject({
      versionNo: 3,
      bindings: [
        {
          nodeKey: "task-apply",
          nodeType: "userTask",
          blocks: [{ blockKey: "basic", mode: "VIEW" }],
        },
        { nodeKey: "task-review", nodeType: "userTask", blocks: [] },
      ],
    });
    // 第二次保存 → 40980 冲突横幅
    fireEvent.click(screen.getByRole("button", { name: "保存绑定" }));
    await waitFor(() => {
      expect(screen.getByText("草稿已被他处修改，刷新重试（40980）")).toBeTruthy();
    });
  });

  it("步⑥分派：configSchema 参数表单录入（键集 Input）并入步骤载荷 + 跨节点切换后双配同单保存", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench(
      [true, true, true, true, true, false, false],
      "/design/flow-forms/device-change?step=6",
    );
    await waitFor(() => {
      expect(screen.getByText("填写申请")).toBeTruthy();
    });
    // 节点①填写申请：加步骤 + 选指定人 + 键集参数（configSchema 表单——无 JSON 文本域）
    fireEvent.click(screen.getByRole("button", { name: "＋ 添加分派步骤" }));
    fireEvent.change(screen.getByRole("combobox", { name: "分派器" }), {
      target: { value: "person" },
    });
    const usernamesInput = await screen.findByRole("textbox", { name: "person.usernames" });
    fireEvent.change(usernamesInput, { target: { value: "demo-bob" } });
    expect(screen.queryByRole("textbox", { name: "config（JSON）" })).toBeNull();
    // 切节点②审核：加步骤 + 选指定人 + 键集参数（全量替换两节点须同单齐配）
    fireEvent.click(screen.getByText("审核", { exact: true }));
    fireEvent.click(screen.getByRole("button", { name: "＋ 添加分派步骤" }));
    fireEvent.change(screen.getByRole("combobox", { name: "分派器" }), {
      target: { value: "person" },
    });
    fireEvent.change(await screen.findByRole("textbox", { name: "person.usernames" }), {
      target: { value: "demo-alice" },
    });
    let saved = false;
    stub.on("PUT", /\/api\/flow-forms\/device-change\/node-dispatchers$/, () => {
      saved = true;
      return envelope([
        {
          nodeKey: "task-apply",
          steps: [
            {
              dispatcher: "person",
              op: "REPLACE",
              runIf: "ALWAYS",
              config: { usernames: ["demo-bob"] },
            },
          ],
          multiPersonStrategy: null,
          fallbackChain: [],
          condition: null,
          enabled: true,
        },
        {
          nodeKey: "task-review",
          steps: [
            {
              dispatcher: "person",
              op: "REPLACE",
              runIf: "ALWAYS",
              config: { usernames: ["demo-alice"] },
            },
          ],
          multiPersonStrategy: null,
          fallbackChain: [],
          condition: null,
          enabled: true,
        },
      ]);
    });
    fireEvent.click(screen.getByRole("button", { name: "保存分派" }));
    await waitFor(() => {
      expect(saved).toBe(true);
    });
    const put = stub.calls.find((c) => c.method === "PUT" && c.url.includes("/node-dispatchers"));
    expect(put?.body).toMatchObject({
      versionNo: 3,
      nodes: [
        {
          nodeKey: "task-apply",
          steps: [
            {
              dispatcher: "person",
              op: "REPLACE",
              runIf: "ALWAYS",
              config: { usernames: ["demo-bob"] },
            },
          ],
        },
        {
          nodeKey: "task-review",
          steps: [
            {
              dispatcher: "person",
              op: "REPLACE",
              runIf: "ALWAYS",
              config: { usernames: ["demo-alice"] },
            },
          ],
        },
      ],
    });
  });

  it("步⑥分派：42201 字段级明细逐节点回显（不再只说「N 项」）", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench(
      [true, true, true, true, true, false, false],
      "/design/flow-forms/device-change?step=6",
    );
    await waitFor(() => {
      expect(screen.getByText("填写申请")).toBeTruthy();
    });
    stub.on("PUT", /\/api\/flow-forms\/device-change\/node-dispatchers$/, () => ({
      status: 422,
      body: {
        code: 42201,
        message: "节点分派保存校验未通过（1 项）",
        data: [{ field: "task-review", message: "节点 task-review 步骤 0 config 缺必填" }],
        traceId: "t",
      },
    }));
    fireEvent.click(screen.getByRole("button", { name: "保存分派" }));
    await waitFor(() => {
      expect(screen.getByText(/节点 task-review 步骤 0 config 缺必填/)).toBeTruthy();
    });
  });

  it("步⑥工单分派与流程任务保留独立草稿，保存和清除使用表单版本 CAS", async () => {
    await initLocale();
    stub = stubFetch();
    const flags = [true, true, true, true, true, false, false];
    let versionNo = 17;
    let spec: FlowFormDetail["workOrderDispatch"] = null;
    const path = /\/api\/flow-forms\/device-change\/work-order-dispatch$/;
    stub.on("GET", /\/api\/forms\/device-change$/, () => envelope({ versionNo }));
    stub.on("PUT", path, () => {
      const request = stub.calls.at(-1)?.body as { versionNo: number; spec: typeof spec };
      spec = request.spec;
      return envelope({ versionNo: ++versionNo, spec });
    });
    mountWorkbench(flags, "/design/flow-forms/device-change?step=6", () => ({
      ...detail(flags),
      workOrderDispatch: spec,
    }));
    const nodeTab = await screen.findByRole("tab", { name: "流程任务", selected: true });
    const orderTab = screen.getByRole("tab", { name: "工单分派" });
    fireEvent.click(screen.getByRole("button", { name: "＋ 添加分派步骤" }));
    fireEvent.change(screen.getByRole("textbox", { name: "触发条件" }), {
      target: { value: "priority >= 2" },
    });
    fireEvent.click(orderTab);
    const save = await screen.findByRole("button", { name: "保存工单分派" });
    expect(save).toBeDisabled();
    fireEvent.click(screen.getByRole("button", { name: "＋ 添加分派步骤" }));
    fireEvent.change(screen.getByRole("combobox", { name: "分派器" }), {
      target: { value: "person" },
    });
    fireEvent.change(await screen.findByRole("textbox", { name: "person.usernames" }), {
      target: { value: "draft-owner" },
    });
    fireEvent.click(nodeTab);
    expect(screen.getByRole("textbox", { name: "触发条件" })).toHaveValue("priority >= 2");
    fireEvent.click(orderTab);
    expect(screen.getByRole("textbox", { name: "person.usernames" })).toHaveValue("draft-owner");
    fireEvent.click(save);
    await waitFor(() => expect(save).toBeDisabled());
    expect(stub.calls.filter((call) => call.method === "PUT").map((call) => call.body)).toEqual([
      {
        versionNo: 17,
        spec: {
          steps: [
            {
              dispatcher: "person",
              op: "REPLACE",
              runIf: "ALWAYS",
              config: { usernames: ["draft-owner"] },
            },
          ],
        },
      },
    ]);
    expect(screen.getByRole("button", { name: "校验与发布" })).toBeDisabled();
    fireEvent.click(screen.getByRole("button", { name: "清除工单分派" }));
    fireEvent.click(save);
    await waitFor(() => expect(save).toBeDisabled());
    expect(
      stub.calls
        .filter((call) => call.method === "PUT")
        .map((call) => call.body)
        .at(-1),
    ).toEqual({
      versionNo: 18,
      spec: null,
    });
    fireEvent.click(nodeTab);
    expect(screen.getByRole("textbox", { name: "触发条件" })).toHaveValue("priority >= 2");
  });

  it("步⑥工单分派：CAS 40922 保留本地编辑并反馈冲突", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/forms\/device-change$/, () => envelope({ versionNo: 17 }));
    stub.on("PUT", /\/api\/flow-forms\/device-change\/work-order-dispatch$/, () => conflict(40922));
    mountWorkbench([true, true, true, true, true, false, false]);
    fireEvent.click(await screen.findByRole("tab", { name: "工单分派" }));
    fireEvent.click(await screen.findByRole("button", { name: "＋ 添加分派步骤" }));
    fireEvent.change(screen.getByRole("textbox", { name: "触发条件" }), {
      target: { value: "priority === 3" },
    });
    fireEvent.click(screen.getByRole("button", { name: "保存工单分派" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("刷新后重试（40922）");
    expect(screen.getByRole("textbox", { name: "触发条件" })).toHaveValue("priority === 3");
  });

  it("步⑥工单分派：未绑定流程时不读写草稿", async () => {
    await initLocale();
    stub = stubFetch();
    const flags = [true, true, true, true, true, false, false];
    mountWorkbench(flags, undefined, () => ({
      ...detail(flags),
      summary: { ...detail(flags).summary, processDefKey: null },
    }));
    fireEvent.click(await screen.findByRole("tab", { name: "工单分派" }));
    expect(screen.getByText("请先绑定 BPMN 流程，再配置工单分派。")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "保存工单分派" })).toBeNull();
    expect(stub.calls.some((call) => call.url.endsWith("/api/forms/device-change"))).toBe(false);
  });

  it("步⑦显示最新发布快照中锁定的工单分派规则版本", async () => {
    await initLocale();
    stub = stubFetch();
    const flags = [true, true, true, true, true, true, true];
    stub.on("GET", /\/api\/flow-forms\/device-change\/releases\?/, () => envelope({ items: [] }));
    stub.on("GET", /\/api\/flow-forms\/device-change\/releases\/4$/, () =>
      envelope({ woDispatchRef: { ruleKey: "ff:test", ruleVersion: 2 } }),
    );
    mountWorkbench(flags, "/design/flow-forms/device-change?step=7", () => ({
      ...detail(flags),
      summary: { ...detail(flags).summary, latestReleaseVersion: 4 },
    }));
    expect(await screen.findByText("ff:test · v2")).toBeTruthy();
  });

  it("「按节点预览」按钮 → navigate 独立预览页路由（§11.5 拆页）", async () => {
    await initLocale();
    stub = stubFetch();
    const { router } = mountWorkbench([true, false, false, false, false, false, false]);
    await waitFor(() => {
      expect(screen.getByText("保存表组")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "按节点预览" }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/design/flow-forms/device-change/preview");
    });
    expect(screen.getByText("PREVIEW_PAGE_STUB")).toBeTruthy();
  });

  it("步骤状态进 URL：?step=N 落在解锁域内采纳；点步导航带 step 位", async () => {
    await initLocale();
    stub = stubFetch();
    // 全就绪（unlockedThrough = 6）——?step=3 合法采纳（表单块步内容呈现）
    const mounted = mountWorkbench(
      [true, true, true, true, true, true, true],
      "/design/flow-forms/device-change?step=3",
    );
    await waitFor(() => {
      // 步③表单块内容（块分节标题呈现——基本信息块 Panel）
      expect(screen.getAllByText("基本信息").length).toBeGreaterThan(0);
    });
    // router.state.location.search = 解析对象（history 序列化对纯数字值保持基元形态）
    const stepOf = (search: unknown): string | number | undefined =>
      (search as { step?: string | number }).step;
    expect(Number(stepOf(mounted.router.state.location.search))).toBe(3);
    // 点步④ → URL step 位更新（步骤状态可分享/可回退）
    fireEvent.click(screen.getByText("流程图").closest("button") as HTMLButtonElement);
    await waitFor(() => {
      expect(Number(stepOf(mounted.router.state.location.search))).toBe(4);
    });
  });

  it("步骤 URL 越解锁域不采纳：?step=7 于未就绪会话回落派生 current（硬锁不破）", async () => {
    await initLocale();
    stub = stubFetch();
    mountWorkbench(
      [true, false, false, false, false, false, false],
      "/design/flow-forms/device-change?step=7",
    );
    // 派生 current = 步②（首个未就绪步）——而非越权的步⑦
    await waitFor(() => {
      expect(screen.getByText("保存表组")).toBeTruthy();
    });
    expect(screen.getAllByText("第 2 步 · 表组与关系").length).toBeGreaterThan(0);
  });
});
