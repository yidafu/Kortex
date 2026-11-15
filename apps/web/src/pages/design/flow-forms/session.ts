// 流程表单工作台会话推导（R15 §11.2 七步硬锁——流程表单设计核心设计）。
// 纯函数零请求：页面从 Query 层喂入 FlowFormDetail.readiness / blocks / nodeBindings，
// 推导步骤条五态、硬锁解锁位（「当前就绪」口径——判据 = readiness[i].ready 直读，≠ 资产态推导）、
// 矩阵三态循环与 issue 分组。单测锚 = session.test.ts。

/** 七步就绪态单步（FlowFormReadinessStep 同构子集——纯函数不依赖生成类型） */
export interface ReadinessStep {
  step: string;
  ready: boolean;
  reason: string;
}

export type FlowStepKey = "1" | "2" | "3" | "4" | "5" | "6" | "7";

export const FLOW_STEP_KEYS: readonly FlowStepKey[] = ["1", "2", "3", "4", "5", "6", "7"];

/** 步骤 i18n 键（flowForms.wbSteps.s1..s7——①表结构..⑦校验与发布） */
export const STEP_LABEL_KEYS: Record<FlowStepKey, string> = {
  "1": "flowForms.wbSteps.s1",
  "2": "flowForms.wbSteps.s2",
  "3": "flowForms.wbSteps.s3",
  "4": "flowForms.wbSteps.s4",
  "5": "flowForms.wbSteps.s5",
  "6": "flowForms.wbSteps.s6",
  "7": "flowForms.wbSteps.s7",
};

/** readiness 数组 → 固定七步映射（缺步 = 未就绪占位——后端聚合缺项时前端 fail-closed） */
export function readinessMap(
  readiness: readonly ReadinessStep[],
): Record<FlowStepKey, ReadinessStep> {
  const byStep = new Map(readiness.map((entry) => [entry.step, entry]));
  const out = {} as Record<FlowStepKey, ReadinessStep>;
  for (const key of FLOW_STEP_KEYS) {
    const hit = byStep.get(key);
    out[key] = hit ?? { step: key, ready: false, reason: "" };
  }
  return out;
}

/**
 * 硬锁解锁位（R15 §11.2「当前就绪」口径）：从步①起连续 ready 的步数（0..7）。
 * 消费 = Stepbar mode="wizard" 的 unlockedThrough = count - 1（index 0 基）：
 * 连续就绪步可回看重编辑，首个未就绪步 = 当前行动步（解锁），其后全部锁定。
 */
export function readyCountOf(readiness: readonly ReadinessStep[]): number {
  const map = readinessMap(readiness);
  let count = 0;
  for (const key of FLOW_STEP_KEYS) {
    if (map[key].ready) count += 1;
    else break;
  }
  return count;
}

/** Stepbar 向导形解锁 index（0 基；全就绪 = 6） */
export function unlockedThroughOf(readiness: readonly ReadinessStep[]): number {
  return Math.max(0, readyCountOf(readiness) - 1);
}

/** 当前行动步（第一个未就绪步；全就绪 → 步⑦） */
export function focusStepOf(readiness: readonly ReadinessStep[]): FlowStepKey {
  const count = readyCountOf(readiness);
  return FLOW_STEP_KEYS[Math.min(count, FLOW_STEP_KEYS.length - 1)] ?? "7";
}

export interface DerivedFlowStep {
  key: FlowStepKey;
  /** i18n 键（flowForms.wbSteps.s*） */
  labelKey: string;
  state: "done" | "current" | "todo";
  /** 未就绪原因（就绪时缺省；blockedHint 载体） */
  reason?: string;
}

/**
 * 七步条推导：ready → done（current 步叠加 current）；未就绪 → current（行动步）或 todo。
 * blocked 渲染交 Stepbar wizard 模式（locked = index > unlockedThrough），此处不产 blocked 态。
 */
export function deriveFlowSteps(
  readiness: readonly ReadinessStep[],
  currentKey: FlowStepKey,
): DerivedFlowStep[] {
  const map = readinessMap(readiness);
  return FLOW_STEP_KEYS.map((key) => {
    const entry = map[key];
    const state: DerivedFlowStep["state"] = entry.ready
      ? key === currentKey
        ? "current"
        : "done"
      : key === currentKey
        ? "current"
        : "todo";
    return {
      key,
      labelKey: STEP_LABEL_KEYS[key],
      state,
      reason: entry.ready ? undefined : entry.reason || undefined,
    };
  });
}

// ---- 步⑤ 矩阵三态循环（§11.3⑤：单元格三态「— / 展示 / 编辑」点击循环） ----

export type BindingMode = "VIEW" | "EDIT";

/** — → 展示(VIEW) → 编辑(EDIT) → — */
export function nextBindingMode(current: BindingMode | null): BindingMode | null {
  if (current === null) return "VIEW";
  if (current === "VIEW") return "EDIT";
  return null;
}

/** 节点绑定视图同构子集（NodeBindingView 纯函数化） */
export interface NodeBindingLike {
  nodeKey: string;
  nodeName?: string | null;
  nodeType: string;
  blocks: { blockKey: string; mode: string }[];
}

/** 绑定集 → 矩阵态 nodeKey × blockKey → mode（未知 mode 视 null 容错） */
export function bindingsToMatrix(
  bindings: readonly NodeBindingLike[],
): Map<string, Map<string, BindingMode>> {
  const out = new Map<string, Map<string, BindingMode>>();
  for (const binding of bindings) {
    const cells = new Map<string, BindingMode>();
    for (const block of binding.blocks) {
      if (block.mode === "VIEW" || block.mode === "EDIT") cells.set(block.blockKey, block.mode);
    }
    out.set(binding.nodeKey, cells);
  }
  return out;
}

/** 矩阵态 → 保存载荷 bindings（全量替换语义：每个节点都产出条目，空集 = 无绑定） */
export function matrixToBindings(
  matrix: ReadonlyMap<string, ReadonlyMap<string, BindingMode>>,
  nodeKeys: readonly string[],
  nodeNameOf: (nodeKey: string) => string | null,
): NodeBindingLike[] {
  return nodeKeys.map((nodeKey) => {
    const cells = matrix.get(nodeKey);
    const blocks = [...(cells ?? new Map<string, BindingMode>())].map(([blockKey, mode]) => ({
      blockKey,
      mode,
    }));
    return { nodeKey, nodeName: nodeNameOf(nodeKey), nodeType: "userTask", blocks };
  });
}

/** 未绑块集合（任何节点都未引用的块——行头红标） */
export function unboundBlockKeys(
  blocks: readonly { blockKey: string }[],
  matrix: ReadonlyMap<string, ReadonlyMap<string, BindingMode>>,
): string[] {
  const bound = new Set<string>();
  for (const cells of matrix.values()) {
    for (const blockKey of cells.keys()) bound.add(blockKey);
  }
  return blocks.filter((block) => !bound.has(block.blockKey)).map((block) => block.blockKey);
}

/** 未绑块节点集合（零块的用户任务——列头红标） */
export function emptyNodeKeys(
  nodeKeys: readonly string[],
  matrix: ReadonlyMap<string, ReadonlyMap<string, BindingMode>>,
): string[] {
  return nodeKeys.filter((nodeKey) => (matrix.get(nodeKey)?.size ?? 0) === 0);
}

// ---- 步⑦ issue 分组（checkId/step/fieldKey/nodeKey/message 通用渲染——数据面就绪后零改动接真） ----

/** FlowFormIssue 同构子集 */
export interface IssueLike {
  checkId: string;
  severity: string;
  step: string;
  nodeKey?: string | null;
  blockKey?: string | null;
  fieldKey?: string | null;
  tableName?: string | null;
  message: string;
}

/** issue 按 step 分组升序（step 非 1..7 归入 "7" 尾组容错） */
export function groupIssuesByStep(issues: readonly IssueLike[]): Array<{
  step: FlowStepKey;
  issues: IssueLike[];
}> {
  const buckets = new Map<FlowStepKey, IssueLike[]>();
  for (const issue of issues) {
    const step = (FLOW_STEP_KEYS as readonly string[]).includes(issue.step)
      ? (issue.step as FlowStepKey)
      : "7";
    const bucket = buckets.get(step);
    if (bucket !== undefined) bucket.push(issue);
    else buckets.set(step, [issue]);
  }
  return [...buckets.entries()]
    .sort(([a], [b]) => (a < b ? -1 : 1))
    .map(([step, bucketIssues]) => ({ step, issues: bucketIssues }));
}

/** readiness 未就绪项 → 伪 issue 流（ERROR；校验端点就绪前的可读过渡呈现） */
export function issuesFromReadiness(readiness: readonly ReadinessStep[]): IssueLike[] {
  const map = readinessMap(readiness);
  return FLOW_STEP_KEYS.filter((key) => !map[key].ready).map((key) => ({
    checkId: `Readiness.Step${key}`,
    severity: "ERROR",
    step: key,
    message: map[key].reason || "",
  }));
}

// ---- 步⑥ 分派器封闭集（BuiltinDispatcherKeys 12 键——kortex-api AtomicDispatcher 同源词表） ----

export const DISPATCHER_KEYS: readonly string[] = [
  "org",
  "role",
  "crew",
  "person",
  "region-mapping",
  "roster-duty",
  "expression",
  "skill",
  "initiator-superior",
  "prev-handler-superior",
  "capacity",
  "active",
];

export const DISPATCH_OP_KEYS: readonly string[] = ["REPLACE", "UNION", "INTERSECT"];
export const DISPATCH_RUNIF_KEYS: readonly string[] = ["ALWAYS", "ONLY_IF_EMPTY"];
export const MULTI_PERSON_STRATEGY_KEYS: readonly string[] = [
  "RR",
  "ALL",
  "LEAST_LOAD",
  "RANDOM",
  "SUPERVISOR_FIRST",
  "DUTY_SEQUENCE",
];
export const FALLBACK_CHAIN_KEYS: readonly string[] = ["REGION", "SUPERIOR", "DISPATCH_CENTER"];

/** 分派器 label i18n 键（flowForms.dispatcher.org 等——词表封闭无动态拼接风险） */
export function dispatcherLabelKey(dispatcher: string): string {
  return `flowForms.dispatcher.${dispatcher}`;
}
