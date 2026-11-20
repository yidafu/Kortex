// 步⑥ 节点分派（R15 §11.3⑥ 一期档——左节点列表 + 分派卡编辑：12 类原子分派器封闭集下拉 /
// op / runIf / config JSON 文本域〔configSchema 表单一期降级〕/ 多人策略 / 兜底链排序 / 条件 script；
// PUT node-dispatchers 全量替换 + 流程草稿 CAS 40980。config/condition = 自由 object（D48 边界）。
import { ApiError } from "@kortex/api-client";
import { Button, Empty, Panel, Select, Switch, Tag, Textarea, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  isConflictError,
  isNotImplementedError,
  useNodeDispatchersMutation,
  type FlowFormDetail,
  type NodeDispatchView,
} from "../../api";
import {
  DISPATCHER_KEYS,
  DISPATCH_OP_KEYS,
  DISPATCH_RUNIF_KEYS,
  FALLBACK_CHAIN_KEYS,
  MULTI_PERSON_STRATEGY_KEYS,
  dispatcherLabelKey,
  readinessMap,
  type NodeBindingLike,
} from "../../session";

const styles = stylex.create({
  banner: {
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
  errorBanner: {
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
  layout: { alignItems: "start", display: "flex", gap: 12, minWidth: 0 },
  left: { flex: "0 0 220px", minWidth: 0 },
  main: { display: "flex", flex: "1 1 0%", flexDirection: "column", gap: 12, minWidth: 0 },
  nodeRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    cursor: "pointer",
    display: "flex",
    fontSize: 12.5,
    gap: 6,
    padding: "6px 4px",
  },
  nodeActive: { backgroundColor: "var(--kx-surface-2)", fontWeight: 600 },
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
  grid: { alignItems: "end", display: "flex", flexWrap: "wrap", gap: 8 },
  field: { display: "flex", flexDirection: "column", gap: 3, minWidth: 0 },
  fieldRow: { alignItems: "center", display: "flex", gap: 8 },
  link: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    padding: 0,
    textDecoration: "underline",
  },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  field150: { width: 150 },
  field220: { width: 220 },
  chipRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  danger: { color: "var(--kx-danger)", fontSize: 12 },
  spacer: { flex: 1 },
  footer: { alignItems: "center", display: "flex", gap: 10 },
});

/** config JSON 文本往返（非法 JSON 返回 null——保存前形态守卫，后端 42201 兜底） */
function parseConfigObject(text: string): Record<string, unknown> | null {
  if (text.trim() === "") return {};
  try {
    const parsed: unknown = JSON.parse(text);
    if (parsed !== null && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>;
    }
    return null;
  } catch {
    return null;
  }
}

export function StepDispatch({ formKey, detail }: { formKey: string; detail: FlowFormDetail }) {
  const { t } = useTranslation();
  const { save } = useNodeDispatchersMutation(formKey);
  const userTasks: NodeBindingLike[] = detail.nodeBindings.filter(
    (node) => node.nodeType === "userTask",
  );
  const [selectedKey, setSelectedKey] = useState<string | null>(userTasks[0]?.nodeKey ?? null);
  const [views, setViews] = useState<Record<string, NodeDispatchView>>(() =>
    Object.fromEntries(detail.nodeDispatchers.map((view) => [view.nodeKey, view])),
  );
  const [conflict, setConflict] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [configText, setConfigText] = useState<Record<string, string>>({});
  const [conditionText, setConditionText] = useState<Record<string, string>>({});
  const readiness = readinessMap(detail.readiness);
  const step6 = readiness["6"];

  const selectedConfigText = selectedKey !== null ? (configText[selectedKey] ?? "{}") : "{}";
  const selectedConditionText = selectedKey !== null ? (conditionText[selectedKey] ?? "") : "";
  const configValid = parseConfigObject(selectedConfigText) !== null;

  const viewOf = (nodeKey: string): NodeDispatchView =>
    views[nodeKey] ?? {
      nodeKey,
      steps: [],
      multiPersonStrategy: null,
      fallbackChain: [],
      condition: null,
      enabled: true,
    };

  const patchView = (nodeKey: string, patch: Partial<NodeDispatchView>) => {
    setViews((prev) => ({ ...prev, [nodeKey]: { ...viewOf(nodeKey), ...patch } }));
    setConflict(false);
    setSaveError(null);
  };

  const patchStep = (
    nodeKey: string,
    index: number,
    patch: Partial<NodeDispatchView["steps"][number]>,
  ) => {
    const view = viewOf(nodeKey);
    const steps = view.steps.map((step, i) => (i === index ? { ...step, ...patch } : step));
    patchView(nodeKey, { steps });
  };

  const moveStep = (nodeKey: string, index: number, delta: number) => {
    const view = viewOf(nodeKey);
    const target = index + delta;
    if (target < 0 || target >= view.steps.length) return;
    const steps = [...view.steps];
    const moved = steps.splice(index, 1)[0];
    if (moved === undefined) return;
    steps.splice(target, 0, moved);
    patchView(nodeKey, { steps });
  };

  const doSave = () => {
    if (selectedKey === null) return;
    const config = parseConfigObject(selectedConfigText);
    if (config === null) return;
    const conditionTextTrimmed = selectedConditionText.trim();
    const condition =
      conditionTextTrimmed === ""
        ? null
        : ({ script: conditionTextTrimmed } as Record<string, unknown>);
    patchView(selectedKey, { condition });
    setConflict(false);
    setSaveError(null);
    const nodes = userTasks.map((node) => {
      const view = viewOf(node.nodeKey);
      return node.nodeKey === selectedKey ? { ...view, condition } : view;
    });
    save.mutate(
      { nodes, versionNo: detail.processDraftVersionNo ?? 0 },
      {
        onSuccess: (result) => {
          setViews(Object.fromEntries(result.map((view) => [view.nodeKey, view])));
          toast(t("flowForms.s6Saved"), "success");
        },
        onError: (err) => {
          if (isConflictError(err)) setConflict(true);
          else if (isNotImplementedError(err)) setSaveError(t("flowForms.notImplementedBanner"));
          else
            setSaveError(
              t("flowForms.s6SaveFailed", {
                message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
              }),
            );
        },
      },
    );
  };

  if (userTasks.length === 0) {
    return (
      <div>
        {!step6.ready && (
          <div {...stylex.props(styles.banner)}>
            {t("flowForms.stepNotReady", { reason: step6.reason })}
          </div>
        )}
        <Empty text={t("flowForms.s6NoNodes")} />
      </div>
    );
  }

  const activeKey = selectedKey ?? userTasks[0]?.nodeKey ?? "";

  return (
    <div>
      {!step6.ready && (
        <div {...stylex.props(styles.banner)}>
          {t("flowForms.stepNotReady", { reason: step6.reason })}
        </div>
      )}
      {conflict && <div {...stylex.props(styles.errorBanner)}>{t("flowForms.s6Conflict")}</div>}
      {saveError !== null && <div {...stylex.props(styles.errorBanner)}>{saveError}</div>}
      <div {...stylex.props(styles.layout)}>
        <div {...stylex.props(styles.left)}>
          <Panel title={t("flowForms.s6Title")}>
            {userTasks.map((node) => {
              const view = views[node.nodeKey];
              const noSteps = view === undefined || view.steps.length === 0;
              return (
                <div
                  key={node.nodeKey}
                  {...stylex.props(styles.nodeRow, node.nodeKey === activeKey && styles.nodeActive)}
                  onClick={() => {
                    setSelectedKey(node.nodeKey);
                  }}
                >
                  <span>{node.nodeName ?? node.nodeKey}</span>
                  <div {...stylex.props(styles.spacer)} />
                  {noSteps && <Tag tone="danger">{t("flowForms.s6NoSteps")}</Tag>}
                </div>
              );
            })}
          </Panel>
        </div>
        <div {...stylex.props(styles.main)}>
          <Panel
            title={`${t("flowForms.s6Title")} · ${userTasks.find((node) => node.nodeKey === activeKey)?.nodeName ?? activeKey}`}
            actions={
              <div {...stylex.props(styles.fieldRow)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Enabled")}</span>
                <Switch
                  checked={viewOf(activeKey).enabled}
                  onChange={(checked) => {
                    patchView(activeKey, { enabled: checked });
                  }}
                  ariaLabel={t("flowForms.s6Enabled")}
                />
              </div>
            }
          >
            {viewOf(activeKey).steps.map((step, index) => (
              <div key={index} {...stylex.props(styles.stepCard)}>
                <div {...stylex.props(styles.grid)}>
                  <Tag tone="violet">{t("flowForms.s6StepN", { n: index + 1 })}</Tag>
                  <div {...stylex.props(styles.field, styles.field150)}>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Dispatcher")}</span>
                    <Select
                      value={step.dispatcher}
                      onChange={(value) => {
                        patchStep(activeKey, index, { dispatcher: value });
                      }}
                      ariaLabel={t("flowForms.s6Dispatcher")}
                      size="sm"
                      options={DISPATCHER_KEYS.map((key) => ({
                        value: key,
                        label: t(dispatcherLabelKey(key)),
                      }))}
                    />
                  </div>
                  <div {...stylex.props(styles.field, styles.field150)}>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Op")}</span>
                    <Select
                      value={step.op}
                      onChange={(value) => {
                        patchStep(activeKey, index, { op: value });
                      }}
                      ariaLabel={t("flowForms.s6Op")}
                      size="sm"
                      options={DISPATCH_OP_KEYS.map((key) => ({
                        value: key,
                        label: t(`flowForms.op${key.charAt(0)}${key.slice(1).toLowerCase()}`),
                      }))}
                    />
                  </div>
                  <div {...stylex.props(styles.field, styles.field150)}>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6RunIf")}</span>
                    <Select
                      value={step.runIf}
                      onChange={(value) => {
                        patchStep(activeKey, index, { runIf: value });
                      }}
                      ariaLabel={t("flowForms.s6RunIf")}
                      size="sm"
                      options={DISPATCH_RUNIF_KEYS.map((key) => ({
                        value: key,
                        label: t(
                          key === "ALWAYS" ? "flowForms.runIfAlways" : "flowForms.runIfOnlyIfEmpty",
                        ),
                      }))}
                    />
                  </div>
                  <div {...stylex.props(styles.spacer)} />
                  <Button size="sm" onClick={() => moveStep(activeKey, index, -1)}>
                    ↑ {t("flowForms.s6MoveUp")}
                  </Button>
                  <Button size="sm" onClick={() => moveStep(activeKey, index, 1)}>
                    ↓ {t("flowForms.s6MoveDown")}
                  </Button>
                  <Button
                    size="sm"
                    onClick={() => {
                      patchView(activeKey, {
                        steps: viewOf(activeKey).steps.filter((_, i) => i !== index),
                      });
                    }}
                  >
                    {t("flowForms.s6Delete")}
                  </Button>
                </div>
              </div>
            ))}
            <div>
              <Button
                size="sm"
                onClick={() => {
                  patchView(activeKey, {
                    steps: [
                      ...viewOf(activeKey).steps,
                      { dispatcher: "org", op: "REPLACE", runIf: "ALWAYS", config: {} },
                    ],
                  });
                }}
              >
                ＋ {t("flowForms.s6AddStep")}
              </Button>
            </div>
            <div {...stylex.props(styles.field)}>
              <span {...stylex.props(styles.fieldLabel, configValid ? undefined : styles.danger)}>
                {t("flowForms.s6Config")} {t("flowForms.s6ConfigInvalid")}
              </span>
              <Textarea
                value={selectedConfigText}
                onChange={(value) => {
                  setConfigText((prev) => ({ ...prev, [activeKey]: value }));
                }}
                mono
                rows={4}
                invalid={!configValid}
                ariaLabel={t("flowForms.s6Config")}
                placeholder='{"orgKeys": ["kx-ops"]}'
              />
            </div>
          </Panel>
          <Panel title={t("flowForms.s6Strategy")}>
            <div {...stylex.props(styles.grid)}>
              <div {...stylex.props(styles.field, styles.field220)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Strategy")}</span>
                <Select
                  value={viewOf(activeKey).multiPersonStrategy ?? ""}
                  onChange={(value) => {
                    patchView(activeKey, { multiPersonStrategy: value === "" ? null : value });
                  }}
                  ariaLabel={t("flowForms.s6Strategy")}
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
              <div {...stylex.props(styles.field, styles.field220)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Fallback")}</span>
                <div {...stylex.props(styles.chipRow)}>
                  {(viewOf(activeKey).fallbackChain ?? []).map((key, index) => (
                    <Tag key={key} tone="muted">
                      {t(`flowForms.fallback${key}`)}
                      <button
                        type="button"
                        aria-label={`${t("flowForms.s6MoveDown")} ${key}`}
                        onClick={() => {
                          const chain = [...(viewOf(activeKey).fallbackChain ?? [])];
                          const target = index + 1;
                          if (target >= chain.length) return;
                          const moved = chain.splice(index, 1)[0];
                          if (moved === undefined) return;
                          chain.splice(target, 0, moved);
                          patchView(activeKey, { fallbackChain: chain });
                        }}
                        style={chipBtnStyle}
                      >
                        ↓
                      </button>
                    </Tag>
                  ))}
                  {FALLBACK_CHAIN_KEYS.filter(
                    (key) => !(viewOf(activeKey).fallbackChain ?? []).includes(key),
                  ).map((key) => (
                    <button
                      key={key}
                      type="button"
                      {...stylex.props(styles.link)}
                      onClick={() => {
                        patchView(activeKey, {
                          fallbackChain: [...(viewOf(activeKey).fallbackChain ?? []), key],
                        });
                      }}
                    >
                      ＋ {t(`flowForms.fallback${key}`)}
                    </button>
                  ))}
                </div>
              </div>
            </div>
            <div {...stylex.props(styles.field)} style={{ marginTop: 8 }}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s6Condition")}</span>
              <Textarea
                value={selectedConditionText}
                onChange={(value) => {
                  setConditionText((prev) => ({ ...prev, [activeKey]: value }));
                }}
                mono
                rows={3}
                ariaLabel={t("flowForms.s6Condition")}
                placeholder="priority >= 3"
              />
            </div>
            <div {...stylex.props(styles.footer)} style={{ marginTop: 12 }}>
              <div {...stylex.props(styles.spacer)} />
              <Button variant="primary" disabled={!configValid || save.isPending} onClick={doSave}>
                {t("flowForms.s6Save")}
              </Button>
            </div>
          </Panel>
        </div>
      </div>
    </div>
  );
}

const chipBtnStyle = {
  backgroundColor: "transparent",
  borderStyle: "none",
  color: "var(--kx-fg)",
  cursor: "pointer",
  fontFamily: "var(--kx-font-sans)",
  fontSize: 12,
  padding: 0,
} as const;
