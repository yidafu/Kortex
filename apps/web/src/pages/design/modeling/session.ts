// 建模会话推导（R14 业务建模工作台——表单设计器核心设计 §2-11-1/§2-11-4）。
// 纯函数零请求：页面从 Query 层喂入会话资产快照，推导步骤条四态（一期 ✓/●/○/⛔，warn 随 FR4 二期）
// 与搭建向导「当前就绪」口径的硬锁解锁位（R14-j：判据 ≠ 步骤条 done 资产态口径）。

export interface ModelingAssets {
  /** 会话锚类型存在（树上命中） */
  hasType: boolean;
  /** 类型启用（发起侧启用语义 = 节点及祖先全启用；一期树 full scope 就近似） */
  typeEnabled: boolean;
  /** 业务号前缀（二级/三级有值——WoTypeNode.prefix） */
  hasPrefix: boolean;
  /** 类型绑定表单存在（R10 单值——GET /wo-types/{typeCode}/form） */
  hasForm: boolean;
  /** 表结构就绪态（FormDef.schemaReady——M04 TableRegistryApi.isSchemaReady 实时聚合） */
  schemaReady: boolean;
  /** 当前已发布版本（0 = 从未发布） */
  publishedVersion: number;
  /** 草稿字段行数（含容器） */
  fieldsCount: number;
  /** 叶子字段总数（容器除外——绑定完备性口径） */
  leafTotal: number;
  /** 已绑定叶子数 */
  leafBound: number;
  /** 流程定义已绑定（GET /flow-forms/{formKey} summary.processDefKey 非空；流程步判据） */
  hasFlowProcess: boolean;
}

export type StepKey = "type" | "table" | "form" | "flow" | "release";

export interface DerivedStep {
  key: StepKey;
  /** i18n 键（modeling.stepType 等） */
  labelKey: string;
  state: "done" | "current" | "todo" | "blocked";
  /** blocked/todo 行动提示 i18n 键 */
  hintKey?: string;
}

const typeReady = (a: ModelingAssets): boolean =>
  a.hasType && a.typeEnabled && a.hasPrefix && a.hasForm;

/**
 * 资产态步骤推导（五步——流程步④随 packages/bpmn 批插回，2026-11-18 todo-list 任务 10）。
 * done 判据 = §2-11-1 资产态口径；current 由页面按活动 tab 叠加（跟随画布）。
 */
export function deriveBaseSteps(a: ModelingAssets): DerivedStep[] {
  const tableBlocked = !a.hasForm;
  const formBlocked = !a.hasForm || !a.schemaReady;
  const prevDone = typeReady(a) && a.schemaReady && a.publishedVersion > 0 && a.hasFlowProcess;
  const anyBlocked = tableBlocked || formBlocked || !typeReady(a);
  return [
    {
      key: "type",
      labelKey: "modeling.stepType",
      state: !a.hasType ? "blocked" : typeReady(a) ? "done" : "todo",
      hintKey: typeReady(a) ? undefined : "modeling.hintType",
    },
    {
      key: "table",
      labelKey: "modeling.stepTable",
      state: tableBlocked ? "blocked" : a.schemaReady ? "done" : "todo",
      hintKey: tableBlocked
        ? "modeling.hintNoForm"
        : a.schemaReady
          ? undefined
          : "modeling.hintTable",
    },
    {
      key: "form",
      labelKey: "modeling.stepForm",
      state: formBlocked ? "blocked" : a.publishedVersion > 0 ? "done" : "todo",
      hintKey: !a.hasForm
        ? "modeling.hintNoForm"
        : !a.schemaReady
          ? "modeling.hintFormTable"
          : a.publishedVersion > 0
            ? undefined
            : "modeling.hintFormPublish",
    },
    {
      key: "flow",
      labelKey: "modeling.stepFlow",
      state: !a.hasForm ? "blocked" : a.hasFlowProcess ? "done" : "todo",
      hintKey: !a.hasForm
        ? "modeling.hintNoForm"
        : a.hasFlowProcess
          ? undefined
          : "modeling.hintFlow",
    },
    {
      key: "release",
      labelKey: "modeling.stepRelease",
      state: prevDone ? "done" : anyBlocked ? "blocked" : "todo",
      hintKey: prevDone ? undefined : "modeling.hintRelease",
    },
  ];
}

/**
 * 搭建向导「当前就绪」连续解锁位（-1..4；R14-j，流程步插回后五段）：
 * ① 类型卡完整；② 表结构就绪（schemaReady 实时聚合 ≈ 最新版过审——在审版不阻塞口径的实时近似）；
 * ③ 表单：已发布版本，或当前草稿绑定完备（服务端 12 规则权威在发布时点——零新端点约束下的前端近似，
 *   代码注释即口径登记）；④ 流程：流程定义已绑定（hasFlowProcess——画布绘制态不锁发布步，
 *   发布序列以流程表单工作台/流程定义发布管线为权威）；⑤ 四段序列可走。
 * 页面消费：unlockedThrough = max(0, readyThrough)——当前行动步恒解锁。
 */
export function wizardReadyThrough(a: ModelingAssets): number {
  if (!typeReady(a)) return -1;
  if (!a.schemaReady) return 0;
  const formReady =
    a.publishedVersion > 0 || (a.fieldsCount > 0 && a.leafTotal > 0 && a.leafBound === a.leafTotal);
  if (!formReady) return 1;
  return a.hasFlowProcess ? 4 : 2;
}

/** 当前步定位（R14-j：第一个未达标步；全达标 → 发布就绪步） */
export function wizardFocusKey(a: ModelingAssets): StepKey {
  const through = wizardReadyThrough(a);
  const order: StepKey[] = ["type", "table", "form", "flow", "release"];
  return order[Math.min(through + 1, 4)] ?? "release";
}

/** 叶子字段计数（容器 subtable 行除外——绑定完备性口径 = 全部叶子字段均有绑定） */
export function leafCountOf(rows: readonly { widget: string; deprecated?: boolean }[]): number {
  return rows.filter((row) => row.widget !== "subtable" && row.deprecated !== true).length;
}
