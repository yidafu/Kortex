// 步⑥ 节点分派（R15 §11.3⑥ 一期档——左节点列表 + 分派管道编辑：原子分派器（清单来自分派器目录
// 接口，前端零硬编码词表）/ 合并方式 / 执行时机 / 每步参数（分派器 configSchema 驱动表单——与分派
// 规则编辑器同一共享件 admin/dispatch/shared/config-schema-form）/ 多人策略 / 兜底链 / 条件；
// PUT node-dispatchers 全量替换 + 流程草稿 CAS 40980。condition = 自由 object（D48 边界）。
// 2026-12-02 布局收口：中=管道卡片（选步展开参数）+ 组合规则 + 触发条件；右=本步达标 + 合并语义。
// 2026-12-06 手写 config JSON 退役：参数经 configSchema 表单录入，结构化对象直存步骤草稿
// （无 JSON 文本往返与重排键位搬移）；定义外的存量键在表单内只读可见、可逐键删除、回写原样保留。
import { ApiError, type ApiFieldIssue } from "@kortex/api-client";
import {
  Button,
  Empty,
  IconButton,
  KeyCap,
  LinkButton,
  ListRow,
  Panel,
  Select,
  Switch,
  Tag,
  Textarea,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useDispatcherCatalog } from "../../../../admin/dispatch/dispatchers/api";
import { ConfigSchemaForm } from "../../../../admin/dispatch/shared/config-schema-form";
import {
  isConflictError,
  isNotImplementedError,
  useNodeDispatchersMutation,
  type FlowFormDetail,
  type NodeDispatchView,
} from "../../api";
import {
  DISPATCH_OP_KEYS,
  DISPATCH_RUNIF_KEYS,
  FALLBACK_CHAIN_KEYS,
  MULTI_PERSON_STRATEGY_KEYS,
  readinessMap,
  type NodeBindingLike,
} from "../../session";
import { KvRow, ReadinessCard, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

const styles = stylex.create({
  banner: {
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    padding: "6px 10px",
  },
  errorBanner: {
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    padding: "6px 10px",
  },
  issueList: { listStyle: "none", margin: "4px 0 0", padding: 0 },
  issueItem: { display: "flex", gap: 4, padding: "1px 0" },
  nodeMain: { display: "flex", flexDirection: "column", gap: 1, minWidth: 0 },
  nodeName: { fontSize: 12.5, fontWeight: 500 },
  nodeKey: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  nodeMeta: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4 },
  stepCard: {
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 8,
    padding: 10,
  },
  stepCardActive: {
    borderColor: "var(--kx-primary)",
    boxShadow: "0 0 0 1px var(--kx-primary)",
  },
  stepHead: { alignItems: "center", display: "flex", gap: 8 },
  stepSelects: {
    display: "grid",
    gap: 8,
    gridTemplateColumns: "minmax(0, 1.7fr) minmax(0, 1fr) minmax(0, 1fr)",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "minmax(0, 1.4fr) minmax(0, 1fr) minmax(0, 1fr)",
    },
  },
  field: { display: "flex", flexDirection: "column", gap: 3, minWidth: 0 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  stepActions: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4, marginLeft: "auto" },
  configRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  configChip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 4,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    padding: "1px 6px",
  },
  configArea: {
    borderTop: "1px solid var(--kx-border)",
    paddingTop: 10,
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
  footer: { alignItems: "center", display: "flex", gap: 10, paddingTop: 4 },
  grid2: { display: "grid", gap: 12, gridTemplateColumns: "minmax(0, 1fr) minmax(0, 1fr)" },
  chipRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  code: { fontFamily: "var(--kx-font-mono)", fontSize: 11.5 },
  semRow: {
    borderBottom: "1px dashed var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 2,
    padding: "7px 0",
  },
  semTitle: { alignItems: "center", display: "flex", gap: 6, fontSize: 12.5, fontWeight: 500 },
  semDesc: { color: "var(--kx-fg-muted)", fontSize: 11.5, lineHeight: 1.55 },
});

type Step = NodeDispatchView["steps"][number];

/** 分派器键归一（spec 大写下划线词表 → 运行期小写连字符——后端 NodeDispatchDsl.normalizeDispatcher
 * 同语义词表对齐；目录 typeKey / configSchema 查询键 = 归一形，存量大写 spec 直配在此归一口径显示） */
function normalizeDispatcherKey(raw: string): string {
  return raw.trim().toLowerCase().replace(/_/g, "-");
}

/** 步骤 config 归一为对象（契约 required object；缺位/非对象形态防御回落空对象——表单只读写对象） */
function asConfig(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : {};
}

function normalizeView(view: NodeDispatchView): NodeDispatchView {
  return {
    ...view,
    steps: view.steps.map((step) => ({
      ...step,
      dispatcher: normalizeDispatcherKey(step.dispatcher),
      config: asConfig(step.config),
    })),
  };
}

function summaryOf(config: Record<string, unknown>): [string, string][] {
  return Object.entries(config)
    .slice(0, 3)
    .map(([key, value]) => {
      const text =
        typeof value === "string"
          ? value
          : typeof value === "number" || typeof value === "boolean"
            ? String(value)
            : Array.isArray(value)
              ? `[${value.length}]`
              : "{…}";
      return [key, text];
    });
}

/** 「添加分派步骤」缺省分派器 = 产品缺省选择（可选集恒来自目录；该键停用/缺席时回落目录首个启用项） */
const DEFAULT_STEP_DISPATCHER = "org";

const emptyView = (nodeKey: string): NodeDispatchView => ({
  nodeKey,
  steps: [],
  multiPersonStrategy: null,
  fallbackChain: [],
  condition: null,
  enabled: true,
});

export function StepDispatch({
  formKey,
  detail,
  onNext,
}: {
  formKey: string;
  detail: FlowFormDetail;
  onNext?: () => void;
}) {
  const { t } = useTranslation();
  const { save } = useNodeDispatchersMutation(formKey);
  // 分派器目录 = 可选集唯一来源（清单与启停——前端零硬编码词表）；configSchema 经共享表单按 typeKey 取
  const catalog = useDispatcherCatalog();
  const userTasks: NodeBindingLike[] = detail.nodeBindings.filter(
    (node) => node.nodeType === "userTask",
  );
  const [selectedKey, setSelectedKey] = useState<string | null>(userTasks[0]?.nodeKey ?? null);
  const [views, setViews] = useState<Record<string, NodeDispatchView>>(() =>
    Object.fromEntries(detail.nodeDispatchers.map((view) => [view.nodeKey, normalizeView(view)])),
  );
  const [conflict, setConflict] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  // 42201 字段级明细（field = nodeKey）——逐节点回显，点击可跳转该节点（保存失败不再只说「N 项」）
  const [saveIssues, setSaveIssues] = useState<readonly ApiFieldIssue[]>([]);
  const [conditionText, setConditionText] = useState<Record<string, string>>({});
  // 每节点展开参数表的步骤下标（同一时刻仅一步展开——参数表随选中步骤挂载）
  const [activeStep, setActiveStep] = useState<Record<string, number>>({});
  const readiness = readinessMap(detail.readiness);
  const step6 = readiness["6"];

  const catalogItems = catalog.data ?? [];
  const enabledItems = catalogItems.filter((item) => item.enabled);

  const viewOf = (nodeKey: string): NodeDispatchView => views[nodeKey] ?? emptyView(nodeKey);

  const conditionOf = (nodeKey: string): string => {
    if (conditionText[nodeKey] !== undefined) return conditionText[nodeKey];
    const condition = viewOf(nodeKey).condition as { script?: string } | null | undefined;
    return typeof condition?.script === "string" ? condition.script : "";
  };
  const activeStepOf = (nodeKey: string): number => activeStep[nodeKey] ?? 0;

  /** 分派器下拉选项 = 目录启用项（现选中项已停用时保留在场——可辨可换）；目录未就绪 = 仅现值占位 */
  const dispatcherOptionsFor = (current: string) => {
    const pool = enabledItems.some((item) => item.typeKey === current)
      ? enabledItems
      : [...enabledItems, ...catalogItems.filter((item) => item.typeKey === current)];
    return pool.length === 0
      ? [{ value: current, label: current }]
      : pool.map((item) => ({ value: item.typeKey, label: item.title }));
  };

  const patchView = (
    nodeKey: string,
    patch: Partial<NodeDispatchView> | ((view: NodeDispatchView) => Partial<NodeDispatchView>),
  ) => {
    // 函数式更新：参数表逐键回写取最新草稿，不依赖渲染闭包快照
    setViews((prev) => {
      const current = prev[nodeKey] ?? emptyView(nodeKey);
      return {
        ...prev,
        [nodeKey]: { ...current, ...(typeof patch === "function" ? patch(current) : patch) },
      };
    });
    setConflict(false);
    setSaveError(null);
    setSaveIssues([]);
  };

  const patchStep = (nodeKey: string, index: number, patch: Partial<Step>) => {
    patchView(nodeKey, (view) => ({
      steps: view.steps.map((step, i) => (i === index ? { ...step, ...patch } : step)),
    }));
  };

  const removeStep = (nodeKey: string, index: number) => {
    patchView(nodeKey, (view) => ({ steps: view.steps.filter((_, i) => i !== index) }));
    setActiveStep((prev) => ({ ...prev, [nodeKey]: Math.max(0, index - 1) }));
  };

  const moveStep = (nodeKey: string, index: number, delta: number) => {
    const target = index + delta;
    if (target < 0 || target >= viewOf(nodeKey).steps.length) return;
    patchView(nodeKey, (view) => {
      const steps = [...view.steps];
      const moved = steps.splice(index, 1)[0];
      if (moved === undefined) return {};
      steps.splice(target, 0, moved);
      return { steps };
    });
    // 参数表容器键含下标——下标变更即重挂（NumberField 本地态按移动后的步骤重播种）
    setActiveStep((prev) => ({ ...prev, [nodeKey]: target }));
  };

  const addStep = (nodeKey: string) => {
    const dispatcher =
      enabledItems.find((item) => item.typeKey === DEFAULT_STEP_DISPATCHER)?.typeKey ??
      enabledItems[0]?.typeKey ??
      DEFAULT_STEP_DISPATCHER;
    patchView(nodeKey, (view) => ({
      steps: [...view.steps, { dispatcher, op: "REPLACE", runIf: "ALWAYS", config: {} }],
    }));
    setActiveStep((prev) => ({ ...prev, [nodeKey]: viewOf(nodeKey).steps.length }));
  };

  const configuredNodes = userTasks.filter((node) => viewOf(node.nodeKey).steps.length > 0).length;
  const emptyNodes = userTasks.length - configuredNodes;
  // 分派器可用性：全部已配步骤的分派器须在目录内且启用（停用/未注册 → 运行期无法解析）
  const unavailable = userTasks.reduce(
    (count, node) =>
      count +
      viewOf(node.nodeKey).steps.filter((step) => {
        const item = catalogItems.find((candidate) => candidate.typeKey === step.dispatcher);
        return item === undefined || !item.enabled;
      }).length,
    0,
  );
  const catalogCheck = !catalog.isSuccess
    ? {
        state: "warn" as const,
        hint: catalog.isError
          ? t("flowForms.s6CheckCatalogFailed")
          : t("flowForms.s6CheckCatalogLoading"),
      }
    : unavailable === 0
      ? { state: "ok" as const, hint: t("flowForms.s6CheckConfigOk") }
      : { state: "bad" as const, hint: t("flowForms.s6CheckConfigHint", { count: unavailable }) };

  const doSave = () => {
    if (selectedKey === null) return;
    setConflict(false);
    setSaveError(null);
    setSaveIssues([]);
    const nodes = userTasks.map((node) => {
      const view = viewOf(node.nodeKey);
      const conditionRaw = conditionOf(node.nodeKey).trim();
      const condition =
        conditionRaw === "" ? null : ({ script: conditionRaw } as Record<string, unknown>);
      return { ...view, condition, steps: view.steps.map((step) => ({ ...step })) };
    });
    save.mutate(
      { nodes, versionNo: detail.processDraftVersionNo ?? 0 },
      {
        onSuccess: (result) => {
          setViews(Object.fromEntries(result.map((view) => [view.nodeKey, normalizeView(view)])));
          toast(t("flowForms.s6Saved"), "success");
        },
        onError: (err) => {
          if (isConflictError(err)) setConflict(true);
          else if (isNotImplementedError(err)) setSaveError(t("flowForms.notImplementedBanner"));
          else {
            setSaveError(
              t("flowForms.s6SaveFailed", {
                message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
              }),
            );
            setSaveIssues(err instanceof ApiError ? err.issues : []);
          }
        },
      },
    );
  };

  const checks = [
    {
      label: t("flowForms.s6CheckNodes"),
      state: emptyNodes === 0 ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s6CheckNodesHint", {
        configured: configuredNodes,
        total: userTasks.length,
      }),
    },
    { label: t("flowForms.s6CheckConfig"), ...catalogCheck },
    {
      label: t("flowForms.s6CheckEnabled"),
      state: userTasks.some((node) => viewOf(node.nodeKey).enabled)
        ? ("ok" as const)
        : ("warn" as const),
      hint: t("flowForms.s6CheckEnabledHint"),
    },
  ];

  const activeNode = userTasks.find((node) => node.nodeKey === selectedKey) ?? userTasks[0] ?? null;
  const activeKey = activeNode?.nodeKey ?? "";
  const activeView = viewOf(activeKey);
  const activeIndex = Math.min(activeStepOf(activeKey), Math.max(0, activeView.steps.length - 1));

  if (userTasks.length === 0) {
    return (
      <StepScaffold
        banner={
          !step6.ready ? (
            <div {...stylex.props(styles.banner)}>
              {t("flowForms.stepNotReady", { reason: step6.reason })}
            </div>
          ) : undefined
        }
        center={<Empty text={t("flowForms.s6NoNodes")} />}
      />
    );
  }

  const conditionValue = conditionOf(activeKey);

  return (
    <StepScaffold
      banner={
        <>
          {!step6.ready && (
            <div {...stylex.props(styles.banner)}>
              {t("flowForms.stepNotReady", { reason: step6.reason })}
            </div>
          )}
          {conflict && <div {...stylex.props(styles.errorBanner)}>{t("flowForms.s6Conflict")}</div>}
          {saveError !== null && (
            <div {...stylex.props(styles.errorBanner)}>
              <div>{saveError}</div>
              {saveIssues.length > 0 && (
                <ul {...stylex.props(styles.issueList)}>
                  {saveIssues.map((issue, index) => (
                    <li key={`${issue.field}-${index}`} {...stylex.props(styles.issueItem)}>
                      <LinkButton
                        onClick={() => {
                          setSelectedKey(issue.field);
                        }}
                      >
                        {userTasks.find((node) => node.nodeKey === issue.field)?.nodeName ??
                          issue.field}
                      </LinkButton>
                      <span>：{issue.message}</span>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}
        </>
      }
      left={
        <Panel
          title={t("flowForms.s6NodeList")}
          hint={t("flowForms.s6NodeCount", {
            configured: configuredNodes,
            total: userTasks.length,
          })}
        >
          {userTasks.map((node) => {
            const view = viewOf(node.nodeKey);
            const noSteps = view.steps.length === 0;
            return (
              <ListRow
                key={node.nodeKey}
                selected={node.nodeKey === activeKey}
                onClick={() => {
                  setSelectedKey(node.nodeKey);
                }}
              >
                <span {...stylex.props(styles.nodeMain)}>
                  <span {...stylex.props(styles.nodeName)}>{node.nodeName ?? node.nodeKey}</span>
                  <span {...stylex.props(styles.nodeKey)}>{node.nodeKey}</span>
                </span>
                <span {...stylex.props(styles.spacer)} />
                <span {...stylex.props(styles.nodeMeta)}>
                  {noSteps ? (
                    <Tag tone="danger">{t("flowForms.s6NoSteps")}</Tag>
                  ) : (
                    <Tag tone="muted">
                      {t("flowForms.s6StepCount", { count: view.steps.length })}
                    </Tag>
                  )}
                  {!view.enabled && <Tag tone="muted">{t("flowForms.s6Disabled")}</Tag>}
                </span>
              </ListRow>
            );
          })}
        </Panel>
      }
      center={
        <>
          <StepIntro
            step={6}
            title={t("flowForms.s6Title")}
            description={t("flowForms.s6Purpose")}
            actions={
              <Tag tone={emptyNodes === 0 ? "success" : "warning"} dot>
                {emptyNodes === 0
                  ? t("flowForms.s6AllConfigured")
                  : t("flowForms.s6Unconfigured", { count: emptyNodes })}
              </Tag>
            }
          />
          <Panel
            title={`${t("flowForms.s6Pipeline")} · ${activeNode?.nodeName ?? activeKey}`}
            hint={activeKey}
            actions={
              <div {...stylex.props(styles.stepHead)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Enabled")}</span>
                <Switch
                  checked={activeView.enabled}
                  onChange={(checked) => {
                    patchView(activeKey, { enabled: checked });
                  }}
                  ariaLabel={t("flowForms.s6Enabled")}
                />
              </div>
            }
          >
            {activeView.steps.length === 0 ? (
              <div {...stylex.props(styles.muted)}>{t("flowForms.s6NoStepsHint")}</div>
            ) : (
              activeView.steps.map((step, index) => {
                const isActive = index === activeIndex;
                const summary = summaryOf(step.config);
                return (
                  <div
                    key={`${step.dispatcher}-${index}`}
                    {...stylex.props(styles.stepCard, isActive && styles.stepCardActive)}
                  >
                    <div {...stylex.props(styles.stepHead)}>
                      <ListRow
                        variant="chip"
                        selected={isActive}
                        style={{ flexShrink: 0 }}
                        onClick={() => {
                          setActiveStep((prev) => ({ ...prev, [activeKey]: index }));
                        }}
                      >
                        {t("flowForms.s6StepN", { n: index + 1 })}
                      </ListRow>
                      <div {...stylex.props(styles.stepActions)}>
                        <IconButton
                          variant="secondary"
                          size="sm"
                          aria-label={t("flowForms.s6MoveUp")}
                          onClick={() => moveStep(activeKey, index, -1)}
                        >
                          ↑
                        </IconButton>
                        <IconButton
                          variant="secondary"
                          size="sm"
                          aria-label={t("flowForms.s6MoveDown")}
                          onClick={() => moveStep(activeKey, index, 1)}
                        >
                          ↓
                        </IconButton>
                        <IconButton
                          variant="secondary"
                          size="sm"
                          aria-label={t("flowForms.s6Delete")}
                          onClick={() => removeStep(activeKey, index)}
                        >
                          ✕
                        </IconButton>
                      </div>
                    </div>
                    <div {...stylex.props(styles.stepSelects)}>
                      <div {...stylex.props(styles.field)}>
                        <span {...stylex.props(styles.fieldLabel)}>
                          {t("flowForms.s6Dispatcher")}
                        </span>
                        <Select
                          value={step.dispatcher}
                          // 换分派器 = 换参数表：config 清空重填（与分派规则编辑器同口径）
                          onChange={(value) => {
                            patchStep(activeKey, index, { dispatcher: value, config: {} });
                          }}
                          ariaLabel={t("flowForms.s6Dispatcher")}
                          size="sm"
                          options={dispatcherOptionsFor(step.dispatcher)}
                        />
                      </div>
                      <div {...stylex.props(styles.field)}>
                        <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Merge")}</span>
                        <Select
                          value={step.op}
                          onChange={(value) => {
                            patchStep(activeKey, index, { op: value });
                          }}
                          ariaLabel={t("flowForms.s6Merge")}
                          size="sm"
                          options={DISPATCH_OP_KEYS.map((key) => ({
                            value: key,
                            label: t(`flowForms.op${key.charAt(0)}${key.slice(1).toLowerCase()}`),
                          }))}
                        />
                      </div>
                      <div {...stylex.props(styles.field)}>
                        <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6RunWhen")}</span>
                        <Select
                          value={step.runIf}
                          onChange={(value) => {
                            patchStep(activeKey, index, { runIf: value });
                          }}
                          ariaLabel={t("flowForms.s6RunWhen")}
                          size="sm"
                          options={DISPATCH_RUNIF_KEYS.map((key) => ({
                            value: key,
                            label: t(
                              key === "ALWAYS"
                                ? "flowForms.runIfAlways"
                                : "flowForms.runIfOnlyIfEmpty",
                            ),
                          }))}
                        />
                      </div>
                    </div>
                    <div {...stylex.props(styles.configRow)}>
                      {summary.length === 0 ? (
                        <span {...stylex.props(styles.muted)}>{t("flowForms.s6ConfigEmpty")}</span>
                      ) : (
                        summary.map(([key, value]) => (
                          <span key={key} {...stylex.props(styles.configChip)}>
                            {key}: {value}
                          </span>
                        ))
                      )}
                      <LinkButton
                        onClick={() => {
                          setActiveStep((prev) => ({ ...prev, [activeKey]: index }));
                        }}
                      >
                        {isActive ? t("flowForms.s6ConfigEditing") : t("flowForms.s6EditConfig")}
                      </LinkButton>
                    </div>
                    {isActive && (
                      // key = 节点:下标:分派器——任一变更即重挂（参数表本地态随新步骤/新定义重播种）
                      <div
                        key={`${activeKey}:${index}:${step.dispatcher}`}
                        {...stylex.props(styles.configArea)}
                      >
                        <ConfigSchemaForm
                          compact
                          typeKey={step.dispatcher}
                          config={step.config}
                          onChange={(next) => patchStep(activeKey, index, { config: next })}
                        />
                      </div>
                    )}
                  </div>
                );
              })
            )}
            <div>
              <Button size="sm" onClick={() => addStep(activeKey)}>
                ＋ {t("flowForms.s6AddStep")}
              </Button>
            </div>
          </Panel>
          <div {...stylex.props(styles.grid2)}>
            <Panel title={t("flowForms.s6Strategy")} hint={t("flowForms.s6StrategyHint")}>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6MultiStrategy")}</span>
                <Select
                  value={activeView.multiPersonStrategy ?? ""}
                  onChange={(value) => {
                    patchView(activeKey, { multiPersonStrategy: value === "" ? null : value });
                  }}
                  ariaLabel={t("flowForms.s6MultiStrategy")}
                  size="sm"
                  options={[
                    { value: "", label: t("flowForms.strategyNone") },
                    ...MULTI_PERSON_STRATEGY_KEYS.map((key) => ({
                      value: key,
                      label: t(`flowForms.strategy${key}`),
                    })),
                  ]}
                />
              </div>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Fallback")}</span>
                <div {...stylex.props(styles.chipRow)}>
                  {(activeView.fallbackChain ?? []).map((key, index) => (
                    <Tag key={key} tone="muted">
                      <span {...stylex.props(styles.code)}>{index + 1}</span>
                      {t(`flowForms.fallback${key}`)}
                      <IconButton
                        variant="ghost"
                        size="xs"
                        aria-label={`${t("flowForms.s6Delete")} ${key}`}
                        onClick={() => {
                          patchView(activeKey, (view) => ({
                            fallbackChain: (view.fallbackChain ?? []).filter((k) => k !== key),
                          }));
                        }}
                      >
                        ×
                      </IconButton>
                    </Tag>
                  ))}
                  {FALLBACK_CHAIN_KEYS.filter(
                    (key) => !(activeView.fallbackChain ?? []).includes(key),
                  ).map((key) => (
                    <LinkButton
                      key={key}
                      onClick={() => {
                        patchView(activeKey, (view) => ({
                          fallbackChain: [...(view.fallbackChain ?? []), key],
                        }));
                      }}
                    >
                      ＋ {t(`flowForms.fallback${key}`)}
                    </LinkButton>
                  ))}
                </div>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6FallbackHint")}</span>
              </div>
            </Panel>
            <Panel title={t("flowForms.s6Condition")} hint={t("flowForms.s6ConditionHint")}>
              <Textarea
                value={conditionValue}
                onChange={(value) => {
                  setConditionText((prev) => ({ ...prev, [activeKey]: value }));
                }}
                mono
                rows={5}
                ariaLabel={t("flowForms.s6Condition")}
                placeholder="priority >= 3"
              />
              <div {...stylex.props(styles.muted)}>{t("flowForms.s6ConditionNote")}</div>
            </Panel>
          </div>
          <div {...stylex.props(styles.footer)}>
            <span {...stylex.props(styles.muted)}>{t("flowForms.s6FooterHint")}</span>
            <div {...stylex.props(styles.spacer)} />
            {onNext !== undefined && (
              <Button variant="primary" size="sm" disabled={!step6.ready} onClick={onNext}>
                {t("flowForms.s6Next")} →
              </Button>
            )}
          </div>
        </>
      }
      right={
        <>
          <ReadinessCard ready={step6.ready} reason={step6.reason} checks={checks} />
          <Panel title={t("flowForms.s6SemanticsTitle")} hint={t("flowForms.s6SemanticsHint")}>
            <div {...stylex.props(styles.semRow)}>
              <span {...stylex.props(styles.semTitle)}>
                <Tag tone="primary">REPLACE</Tag>
                {t("flowForms.s6SemReplace")}
              </span>
              <span {...stylex.props(styles.semDesc)}>{t("flowForms.s6SemReplaceDesc")}</span>
            </div>
            <div {...stylex.props(styles.semRow)}>
              <span {...stylex.props(styles.semTitle)}>
                <Tag tone="violet">UNION</Tag>
                {t("flowForms.s6SemUnion")}
              </span>
              <span {...stylex.props(styles.semDesc)}>{t("flowForms.s6SemUnionDesc")}</span>
            </div>
            <div {...stylex.props(styles.semRow)}>
              <span {...stylex.props(styles.semTitle)}>
                <Tag tone="warning">INTERSECT</Tag>
                {t("flowForms.s6SemIntersect")}
              </span>
              <span {...stylex.props(styles.semDesc)}>{t("flowForms.s6SemIntersectDesc")}</span>
            </div>
            <KvRow label={t("flowForms.s6SemFirst")} value={t("flowForms.s6SemFirstValue")} />
            <KvRow
              label={t("flowForms.s6SemEnabled")}
              value={activeView.enabled ? t("flowForms.s6SemOn") : t("flowForms.s6SemOff")}
            />
            <KvRow
              label={t("flowForms.s6SemVersion")}
              value={<KeyCap tone="muted">{`v${detail.processDraftVersionNo ?? 0}`}</KeyCap>}
            />
            <div {...stylex.props(styles.muted)}>{t("flowForms.s6SemNote")}</div>
          </Panel>
        </>
      }
      centerFooter={
        <div {...stylex.props(styles.footer)}>
          <div {...stylex.props(styles.spacer)} />
          <Button variant="primary" disabled={save.isPending} onClick={doSave}>
            {t("flowForms.s6Save")}
          </Button>
        </div>
      }
    />
  );
}
