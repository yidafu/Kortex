// 步⑥ 节点分派（R15 §11.3⑥ 一期档——左节点列表 + 分派管道编辑：原子分派器（清单来自分派器目录
// 接口，前端零硬编码词表）/ 合并方式 / 执行时机 / 每步参数（分派器 configSchema 驱动表单——与分派
// 规则编辑器同一共享件 admin/dispatch/shared/config-schema-form）/ 多人策略 / 兜底链 / 条件；
// PUT node-dispatchers 全量替换 + 流程草稿 CAS 40980。condition = 自由 object（D48 边界）。
// 2026-12-02 布局收口：中=管道卡片（选步展开参数）+ 组合规则 + 触发条件；右=本步达标 + 合并语义。
// 2026-12-06 手写 config JSON 退役：参数经 configSchema 表单录入，结构化对象直存步骤草稿
// （无 JSON 文本往返与重排键位搬移）；定义外的存量键在表单内只读可见、可逐键删除、回写原样保留。
import { ApiError, type ApiFieldIssue } from "@kortex/api-client";
import { Button, Empty, KeyCap, LinkButton, ListRow, Panel, Tabs, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useDispatcherCatalog } from "../../../../admin/dispatch/dispatchers/api";
import {
  isConflictError,
  isNotImplementedError,
  useNodeDispatchersMutation,
  type FlowFormDetail,
  type NodeDispatchView,
} from "../../api";
import { readinessMap, type NodeBindingLike } from "../../session";
import { DispatchPipeline, normalizeDispatchSpec } from "./dispatch-pipeline";
import { KvRow, ReadinessCard, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";
import { StepWorkOrderDispatch } from "./step-work-order-dispatch";

const tabsLayout = stylex.create({
  root: { display: "flex", flex: 1, flexDirection: "column", gap: 10, minHeight: 0, minWidth: 0 },
  panel: { display: "flex", flex: 1, minHeight: 0, minWidth: 0 },
  hidden: { display: "none" },
});

type DispatchProps = { formKey: string; detail: FlowFormDetail; onNext?: () => void };

export function StepDispatch(props: DispatchProps) {
  const { t } = useTranslation();
  const [tab, setTab] = useState("node");
  const [hasOpenedWorkOrder, setHasOpenedWorkOrder] = useState(false);
  const nodeTab = t("flowForms.s6NodeTab");
  const workOrderTab = t("flowForms.s6WorkOrderTab");
  return (
    <div {...stylex.props(tabsLayout.root)}>
      <Tabs
        ariaLabel={t("flowForms.s6Title")}
        tabs={[
          { key: "node", label: nodeTab },
          { key: "work-order", label: workOrderTab },
        ]}
        activeKey={tab}
        onChange={(key) => {
          setTab(key);
          if (key === "work-order") setHasOpenedWorkOrder(true);
        }}
      />
      <div
        role="tabpanel"
        aria-label={nodeTab}
        hidden={tab !== "node"}
        {...stylex.props(tabsLayout.panel, tab !== "node" && tabsLayout.hidden)}
      >
        <StepNodeDispatch {...props} />
      </div>
      {hasOpenedWorkOrder && (
        <div
          role="tabpanel"
          aria-label={workOrderTab}
          hidden={tab !== "work-order"}
          {...stylex.props(tabsLayout.panel, tab !== "work-order" && tabsLayout.hidden)}
        >
          <StepWorkOrderDispatch
            formKey={props.formKey}
            bound={Boolean(props.detail.summary.processDefKey)}
          />
        </div>
      )}
    </div>
  );
}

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
  spacer: { flex: 1 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  footer: { alignItems: "center", display: "flex", gap: 10, paddingTop: 4 },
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

const emptyView = (nodeKey: string): NodeDispatchView => ({
  nodeKey,
  steps: [],
  multiPersonStrategy: null,
  fallbackChain: [],
  condition: null,
  enabled: true,
});

function StepNodeDispatch({ formKey, detail, onNext }: DispatchProps) {
  const { t } = useTranslation();
  const { save } = useNodeDispatchersMutation(formKey);
  // 分派器目录 = 可选集唯一来源（清单与启停——前端零硬编码词表）；configSchema 经共享表单按 typeKey 取
  const catalog = useDispatcherCatalog();
  const userTasks: NodeBindingLike[] = detail.nodeBindings.filter(
    (node) => node.nodeType === "userTask",
  );
  const [selectedKey, setSelectedKey] = useState<string | null>(userTasks[0]?.nodeKey ?? null);
  const [views, setViews] = useState<Record<string, NodeDispatchView>>(() =>
    Object.fromEntries(
      detail.nodeDispatchers.map((view) => [view.nodeKey, normalizeDispatchSpec(view)]),
    ),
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
  const viewOf = (nodeKey: string): NodeDispatchView => views[nodeKey] ?? emptyView(nodeKey);

  const conditionOf = (nodeKey: string): string => {
    if (conditionText[nodeKey] !== undefined) return conditionText[nodeKey];
    const condition = viewOf(nodeKey).condition as { script?: string } | null | undefined;
    return typeof condition?.script === "string" ? condition.script : "";
  };
  const activeStepOf = (nodeKey: string): number => activeStep[nodeKey] ?? 0;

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
          setViews(
            Object.fromEntries(result.map((view) => [view.nodeKey, normalizeDispatchSpec(view)])),
          );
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
          <DispatchPipeline
            spec={activeView}
            scopeKey={activeKey}
            title={`${t("flowForms.s6Pipeline")} · ${activeNode?.nodeName ?? activeKey}`}
            activeIndex={activeIndex}
            setActiveStep={(index) => setActiveStep((prev) => ({ ...prev, [activeKey]: index }))}
            patchSpec={(patch) => patchView(activeKey, patch)}
            conditionValue={conditionValue}
            onConditionChange={(value) =>
              setConditionText((prev) => ({ ...prev, [activeKey]: value }))
            }
            enabled={activeView.enabled}
            onToggle={(enabled) => patchView(activeKey, { enabled })}
            emptyHint={t("flowForms.s6NoStepsHint")}
            conditionNote={t("flowForms.s6ConditionNote")}
          />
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
