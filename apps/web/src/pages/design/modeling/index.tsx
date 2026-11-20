// 业务建模工作台（R14——表单设计器核心设计 §2-11；一期最小壳随 C6，流程画布随 packages/bpmn 批插回）。
// P3 变体 FULL 出血：左 216 类型树 · 中 1fr（stepbar 横贯 + 会话 tab）· 右 296 会话上下文。
// 会话解析链（R14-b）：wo_type → form（R10 单值）→ 流程（绑定表单的 flow-form 聚合投影 processDefKey）。
import { Empty, KeyCap, Panel, Stepbar, StepbarMini, Tabs, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { Suspense, lazy, useEffect, useMemo, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { FormDesignerPage } from "../forms/$formKey";
import { useFlowForm } from "../flow-forms/api";
import { BindingOverview } from "./components/binding-overview";
import { TypeCard } from "./components/type-card";
import { TypeTreeNav } from "./components/type-tree-nav";
import { WizardPanel } from "./components/wizard-panel";
import {
  locateType,
  useWoTypeBoundForm,
  useWoTypeTree,
  useFormBindings,
  useFormDef,
  useFormFields,
} from "./api";
import {
  deriveBaseSteps,
  leafCountOf,
  wizardFocusKey,
  wizardReadyThrough,
  type ModelingAssets,
  type StepKey,
} from "./session";

// 画布惰性 chunk（bpmn-js 数百 KB 不进首包——React.lazy 边界 + rolldown 自动分包）
const FlowCanvas = lazy(() => import("@/components/flow-canvas"));

const styles = stylex.create({
  page: {
    display: "flex",
    gap: 16,
    height: "calc(100vh - 48px)",
    minWidth: 0,
    overflow: "hidden",
    padding: "16px 24px",
  },
  left: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexShrink: 0,
    flexDirection: "column",
    minWidth: 0,
    overflow: "hidden",
    width: 216,
  },
  leftHead: {
    borderBottom: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    minHeight: 40,
    padding: "10px 12px 0",
  },
  leftBody: { display: "flex", flex: "1 1 0%", flexDirection: "column", minHeight: 0 },
  main: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 12,
    minWidth: 0,
  },
  aside: { display: "flex", flexDirection: "column", flexShrink: 0, gap: 12, width: 296 },
  emptyMain: { alignItems: "center", display: "flex", flex: "1 1 0%", flexDirection: "column" },
  tabScroll: { flex: "1 1 0%", minHeight: 0, overflowY: "auto" },
});

type TabKey = "overview" | "canvas" | "flow" | "binding" | "wizard";

const TAB_TO_STEP: Partial<Record<TabKey, StepKey>> = { canvas: "form", flow: "flow" };

export function ModelingWorkbenchPage({ typeCode }: { typeCode?: string }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [tab, setTab] = useState<TabKey>("overview");
  const tree = useWoTypeTree();
  const located = useMemo(
    () => (typeCode !== undefined ? locateType(tree.data ?? [], typeCode) : null),
    [tree.data, typeCode],
  );
  const boundForm = useWoTypeBoundForm(typeCode ?? null);
  const formKey = boundForm.data?.formKey ?? null;
  const formDef = useFormDef(formKey);
  const fields = useFormFields(formKey);
  const bindings = useFormBindings(formKey);
  // 流程资产（流程画布页签 + 流程步判据）——绑定表单的 flow-form 聚合投影；无表单会话不取数
  const flowForm = useFlowForm(formKey ?? "", formKey !== null);
  const processDefKey = flowForm.data?.summary.processDefKey ?? null;

  // R14-j：空会话（无绑定表单）自动进入搭建向导（每类型会话只自动一次；显式入口可重进）
  const autoWizardDone = useRef(false);
  useEffect(() => {
    if (typeCode !== undefined && boundForm.data === null && !autoWizardDone.current) {
      autoWizardDone.current = true;
      setTab("wizard");
    }
  }, [typeCode, boundForm.data]);

  const leafKeys = useMemo(
    () =>
      new Set(
        fields.data
          ?.filter((row) => row.widget !== "subtable" && row.deprecated !== true)
          .map((row) => row.fieldKey) ?? [],
      ),
    [fields.data],
  );

  const assets: ModelingAssets = useMemo(
    () => ({
      hasType: located !== null,
      typeEnabled: located?.node.status === "ENABLED",
      hasPrefix: located !== null && located.node.prefix !== null,
      hasForm: boundForm.data !== null && boundForm.data !== undefined,
      schemaReady: formDef.data?.schemaReady === true,
      publishedVersion: formDef.data?.currentVersion ?? 0,
      fieldsCount: fields.data?.length ?? 0,
      leafTotal: leafCountOf(fields.data ?? []),
      leafBound: (bindings.data ?? []).filter((binding) => leafKeys.has(binding.fieldKey)).length,
      hasFlowProcess: processDefKey !== null,
    }),
    [located, boundForm.data, formDef.data, fields.data, bindings.data, leafKeys, processDefKey],
  );

  // 步骤条：资产态推导 + current 跟随活动 tab（done 保持 done；向导 tab current = 定位步）
  const steps = useMemo(() => {
    const base = deriveBaseSteps(assets);
    const currentStep =
      tab === "wizard"
        ? wizardReadyThrough(assets) < 0
          ? "type"
          : wizardFocusKey(assets)
        : TAB_TO_STEP[tab];
    if (currentStep === undefined) return base;
    return base.map((step) =>
      step.key === currentStep && step.state !== "done"
        ? { ...step, state: "current" as const }
        : step,
    );
  }, [assets, tab]);

  const unlockedThrough = Math.max(0, wizardReadyThrough(assets));
  const openDesigner = () => {
    if (formKey !== null) void navigate({ to: "/design/forms/$formKey", params: { formKey } });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.left)}>
        <div {...stylex.props(styles.leftHead)}>{t("modeling.title")}</div>
        <div {...stylex.props(styles.leftBody)}>
          <TypeTreeNav
            tree={tree.data ?? []}
            activeTypeCode={typeCode ?? null}
            onSelect={(code) => {
              void navigate({ to: "/design/modeling/$typeCode", params: { typeCode: code } });
            }}
          />
        </div>
      </div>
      <div {...stylex.props(styles.main)}>
        {typeCode === undefined || located === null ? (
          <div {...stylex.props(styles.emptyMain)}>
            <Empty text={t("modeling.pickType")} />
          </div>
        ) : (
          <>
            <Stepbar
              steps={steps.map((step) => ({
                key: step.key,
                label: t(step.labelKey),
                state: step.state,
                blockedHint: step.hintKey !== undefined ? t(step.hintKey) : undefined,
              }))}
              mode={tab === "wizard" ? "wizard" : "free"}
              unlockedThrough={unlockedThrough}
              onStepClick={(step) => {
                const target: Record<string, TabKey> = {
                  type: "overview",
                  table: "overview",
                  form: "canvas",
                  flow: "flow",
                  release: "wizard",
                };
                setTab(target[step.key] ?? "overview");
              }}
            />
            <Tabs
              activeKey={tab}
              onChange={(key) => {
                setTab(key as TabKey);
              }}
              tabs={[
                { key: "overview", label: t("modeling.tabOverview") },
                { key: "canvas", label: t("modeling.tabCanvas") },
                { key: "flow", label: t("modeling.tabFlowCanvas") },
                { key: "binding", label: t("modeling.tabBinding") },
                { key: "wizard", label: t("modeling.tabWizard") },
              ]}
            />
            <div {...stylex.props(styles.tabScroll)}>
              {tab === "overview" && (
                <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
                  <TypeCard
                    typeCode={typeCode}
                    typeName={located.node.name}
                    crumb={located.ancestors.map((node) => node.name).join(" / ") || "/"}
                    prefix={located.node.prefix}
                    status={located.node.status}
                    boundForm={boundForm.data ?? null}
                    onOpenDesigner={openDesigner}
                    onOpenFlow={() => {
                      setTab("flow");
                    }}
                  />
                  <BindingOverview
                    fields={fields.data ?? []}
                    bindings={bindings.data ?? []}
                    onOpenDesigner={openDesigner}
                  />
                </div>
              )}
              {tab === "canvas" &&
                (formKey === null ? (
                  <Empty
                    text={t("modeling.hintNoForm")}
                    action={
                      <button
                        type="button"
                        onClick={() => void navigate({ to: "/design/forms" })}
                        style={linkButton}
                      >
                        {t("modeling.wizardActionFormList")} →
                      </button>
                    }
                  />
                ) : (
                  <div style={{ display: "flex", flexDirection: "column", minHeight: 0 }}>
                    <div
                      style={{
                        alignItems: "center",
                        backgroundColor: "var(--kx-surface)",
                        borderBottom: "1px solid var(--kx-border)",
                        display: "flex",
                        gap: 12,
                        height: 38,
                        paddingInline: 12,
                      }}
                    >
                      <button
                        type="button"
                        onClick={() => {
                          setTab("overview");
                        }}
                        style={{
                          backgroundColor: "transparent",
                          borderStyle: "none",
                          color: "var(--kx-primary)",
                          cursor: "pointer",
                          fontFamily: "var(--kx-font-sans)",
                          fontSize: 12.5,
                          padding: 0,
                        }}
                      >
                        ← {t("modeling.tabOverview")}
                      </button>
                      <StepbarMini
                        steps={steps.map((step) => ({ ...step, label: t(step.labelKey) }))}
                        currentKey="form"
                      />
                      <KeyCap tone="violet">{typeCode}</KeyCap>
                      <KeyCap>{formKey}</KeyCap>
                    </div>
                    <div
                      style={{
                        display: "flex",
                        flex: "1 1 0%",
                        flexDirection: "column",
                        minHeight: 0,
                      }}
                    >
                      <FormDesignerPage formKey={formKey} />
                    </div>
                  </div>
                ))}
              {tab === "flow" && (
                <div style={{ display: "flex", flexDirection: "column", minHeight: 0 }}>
                  {/* R14-i 会话上下文条：返回工作台 + 迷你步骤条 current 跟随画布 + 会话资产锚 */}
                  <div
                    style={{
                      alignItems: "center",
                      backgroundColor: "var(--kx-surface)",
                      borderBottom: "1px solid var(--kx-border)",
                      display: "flex",
                      gap: 12,
                      height: 38,
                      paddingInline: 12,
                    }}
                  >
                    <button
                      type="button"
                      onClick={() => {
                        setTab("overview");
                      }}
                      style={{
                        backgroundColor: "transparent",
                        borderStyle: "none",
                        color: "var(--kx-primary)",
                        cursor: "pointer",
                        fontFamily: "var(--kx-font-sans)",
                        fontSize: 12.5,
                        padding: 0,
                      }}
                    >
                      ← {t("modeling.tabOverview")}
                    </button>
                    <StepbarMini
                      steps={steps.map((step) => ({ ...step, label: t(step.labelKey) }))}
                      currentKey="flow"
                    />
                    <KeyCap tone="violet">{typeCode}</KeyCap>
                    {formKey !== null && <KeyCap>{formKey}</KeyCap>}
                  </div>
                  <div
                    style={{
                      display: "flex",
                      flex: "1 1 0%",
                      flexDirection: "column",
                      minHeight: 0,
                    }}
                  >
                    {formKey === null ? (
                      <Empty
                        text={t("modeling.flowNoForm")}
                        action={
                          <button
                            type="button"
                            onClick={() => void navigate({ to: "/design/forms" })}
                            style={linkButton}
                          >
                            {t("modeling.wizardActionFormList")} →
                          </button>
                        }
                      />
                    ) : flowForm.isLoading ? (
                      <Empty text={t("flowForms.wbLoading")} />
                    ) : processDefKey === null ? (
                      <Empty
                        text={t("modeling.flowNoProcess")}
                        action={
                          <button
                            type="button"
                            onClick={() =>
                              void navigate({
                                to: "/design/flow-forms/$formKey",
                                params: { formKey },
                              })
                            }
                            style={linkButton}
                          >
                            {t("modeling.flowActionWorkbench")}
                          </button>
                        }
                      />
                    ) : (
                      <Suspense fallback={<Empty text={t("flowForms.s4CanvasLoading")} />}>
                        <FlowCanvas
                          key={`${formKey}:${processDefKey}`}
                          formKey={formKey}
                          defKey={processDefKey}
                          draftXml={flowForm.data?.processDraft ?? null}
                          draftVersionNo={flowForm.data?.processDraftVersionNo ?? null}
                        />
                      </Suspense>
                    )}
                  </div>
                </div>
              )}
              {tab === "binding" && (
                <BindingOverview
                  fields={fields.data ?? []}
                  bindings={bindings.data ?? []}
                  onOpenDesigner={openDesigner}
                />
              )}
              {tab === "wizard" && (
                <WizardPanel
                  steps={steps.map((step) => ({ ...step, label: t(step.labelKey) }))}
                  focusKey={wizardFocusKey(assets)}
                  unlockedThrough={unlockedThrough}
                  onOpenDesigner={openDesigner}
                  onOpenTables={() => {
                    void navigate({ to: "/design/tables" });
                  }}
                  onOpenFormList={() => {
                    void navigate({ to: "/design/forms" });
                  }}
                  onFinish={() => {
                    setTab("overview");
                    toast(t("modeling.wizardDone"), "success");
                  }}
                />
              )}
            </div>
          </>
        )}
      </div>
      {typeCode !== undefined && located !== null && (
        <div {...stylex.props(styles.aside)}>
          <Panel title={t("modeling.readinessTitle")}>
            <div style={{ display: "flex", flexDirection: "column", gap: 8, fontSize: 12.5 }}>
              <div>
                <span style={{ color: "var(--kx-fg-muted)" }}>
                  {t("modeling.readinessAsset")}:{" "}
                </span>
                <KeyCap tone="violet">{typeCode}</KeyCap>{" "}
                {formKey !== null && <KeyCap>{formKey}</KeyCap>}
              </div>
              <div>
                <span style={{ color: "var(--kx-fg-muted)" }}>{t("modeling.releaseSequence")}</span>
                <div style={{ color: "var(--kx-fg-muted)", marginTop: 2 }}>
                  {t("modeling.releaseSeqDetail")}
                </div>
              </div>
            </div>
          </Panel>
        </div>
      )}
    </div>
  );
}

const linkButton = {
  backgroundColor: "transparent",
  borderStyle: "none",
  color: "var(--kx-primary)",
  cursor: "pointer",
  fontFamily: "var(--kx-font-sans)",
  fontSize: 12.5,
  padding: 0,
  textDecoration: "underline",
} as const;
