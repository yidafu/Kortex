// /design/modeling/$typeCode 会话壳（R14 会话页签路由化——路由布局方案 §4.2）：
// 壳 = 三栏布局（左 216 类型树 · 中 1fr 会话条 + 步骤条 + RouteTabs + 页签内容 · 右 296 就绪检查）
// + 会话解析链一次供给（wo_type → form → flow-form，context 下发页签子路由）。
// pathname 精确等于 $typeCode 时渲染概览内容，否则 <Outlet />（子路由 = form/flow/bindings/release/wizard，
// 路由接线随 C1——PENDING_ROUTES 白名单）。
// 空会话（未绑定表单）自动进入搭建向导（R14-j——每类型会话只自动一次，仅概览页签时接管导航）。
import { useNavigate, useLocation, Outlet, useParams } from "@tanstack/react-router";
import { Empty, KeyCap, LinkButton, Panel, RouteTabs, Stepbar, StepbarMini } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useCallback, useEffect, useMemo, useRef } from "react";
import { useTranslation } from "react-i18next";
import { useFlowForm } from "../flow-forms/api";
import { TypeTreeNav } from "./components/type-tree-nav";
import { ModelingSessionOverview } from "./session-parts/overview";
import { ModelingSessionContext } from "./session-context";
import {
  deriveBaseSteps,
  leafCountOf,
  wizardFocusKey,
  wizardReadyThrough,
  type ModelingAssets,
  type StepKey,
} from "./session";
import {
  locateType,
  useWoTypeBoundForm,
  useWoTypeTree,
  useFormBindings,
  useFormDef,
  useFormFields,
} from "./api";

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
  scrollBody: { flex: "1 1 0%", minHeight: 0, overflowY: "auto" },
  fillBody: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    minHeight: 0,
    overflow: "hidden",
  },
  sessionBar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexShrink: 0,
    gap: 12,
    height: 38,
    paddingInline: 12,
  },
});

type TabKey = "overview" | "form" | "flow" | "binding" | "release" | "wizard";

/** URL 尾段 → 页签键（$typeCode plain = 概览） */
function tabOfPath(pathname: string, basePath: string): TabKey {
  if (pathname === basePath) return "overview";
  const tail = pathname.slice(basePath.length + 1).split("/")[0] ?? "";
  if (tail === "form") return "form";
  if (tail === "flow") return "flow";
  if (tail === "bindings") return "binding";
  if (tail === "release") return "release";
  if (tail === "wizard") return "wizard";
  return "overview";
}

/** 步骤条步骤点击 → 页签目标（release 页签就位后 release 步直达；type/table 步落概览） */
const STEP_TO_TAB: Record<string, TabKey> = {
  type: "overview",
  table: "overview",
  form: "form",
  flow: "flow",
  release: "release",
};

/** 画布页签（fill 形——内容满高不外滚；概览/绑定/发布/向导 = 滚动形） */
const FILL_TABS: ReadonlySet<TabKey> = new Set<TabKey>(["form", "flow"]);

const TAB_TO_STEP: Partial<Record<TabKey, StepKey>> = { form: "form", flow: "flow" };

export function ModelingTypeSessionPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const { typeCode } = useParams({ from: "/design/modeling/$typeCode" });
  const basePath = `/design/modeling/${typeCode}`;
  const tab = tabOfPath(location.pathname, basePath);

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

  // R14-j：空会话（无绑定表单）自动进入搭建向导（每类型会话只自动一次；显式入口可重进；
  // 仅当前在概览页签时接管导航——深链其他页签不劫持）
  const autoWizardDone = useRef(false);
  useEffect(() => {
    if (located === null) return;
    if (boundForm.data === null && !autoWizardDone.current && location.pathname === basePath) {
      autoWizardDone.current = true;
      void navigate({ href: `${basePath}/wizard` });
    }
  }, [located, boundForm.data, location.pathname, basePath, navigate]);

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

  // 步骤条：资产态推导 + current 跟随活动页签（done 保持 done；向导页签 current = 定位步）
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
  // useCallback（context 值 useMemo dep——每渲染新引用会令 memo 失效）
  const openDesigner = useCallback(() => {
    if (formKey !== null) void navigate({ to: "/design/forms/$formKey", params: { formKey } });
  }, [formKey, navigate]);
  const gotoTab = (target: TabKey): void => {
    const to =
      target === "overview"
        ? basePath
        : `${basePath}/${target === "binding" ? "bindings" : target}`;
    void navigate({ href: to });
  };

  const sessionValue = useMemo(
    () => ({
      typeCode: typeCode ?? "",
      typeName: located?.node.name ?? "",
      ancestorsLabel: located?.ancestors.map((node) => node.name).join(" / ") || "/",
      prefix: located?.node.prefix ?? null,
      typeStatus: located?.node.status ?? "",
      formKey,
      boundForm: boundForm.data ?? null,
      fields: fields.data ?? [],
      bindings: bindings.data ?? [],
      processDefKey,
      flowFormLoading: flowForm.isLoading,
      flowFormDraftXml: flowForm.data?.processDraft ?? null,
      flowFormDraftVersionNo: flowForm.data?.processDraftVersionNo ?? null,
      assets,
      steps,
      wizardFocusKey: wizardFocusKey(assets),
      unlockedThrough,
      openDesigner,
    }),
    [
      typeCode,
      located,
      formKey,
      boundForm.data,
      fields.data,
      bindings.data,
      processDefKey,
      flowForm.isLoading,
      flowForm.data,
      assets,
      steps,
      unlockedThrough,
      openDesigner,
    ],
  );

  if (located === null) {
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
          <div {...stylex.props(styles.emptyMain)}>
            <Empty text={t("modeling.pickType")} />
          </div>
        </div>
      </div>
    );
  }

  return (
    <ModelingSessionContext.Provider value={sessionValue}>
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
          {/* R14-i 会话上下文条（画布稿专用——表单/流程两画布页签；返回工作台 + 迷你步骤条 + 会话资产锚） */}
          {(tab === "form" || tab === "flow") && (
            <div {...stylex.props(styles.sessionBar)}>
              <LinkButton onClick={() => gotoTab("overview")}>
                ← {t("modeling.tabOverview")}
              </LinkButton>
              <StepbarMini
                steps={steps.map((step) => ({ ...step, label: t(step.labelKey) }))}
                currentKey={tab === "flow" ? "flow" : "form"}
              />
              <KeyCap tone="violet">{typeCode}</KeyCap>
              {formKey !== null && <KeyCap>{formKey}</KeyCap>}
            </div>
          )}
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
              gotoTab(STEP_TO_TAB[step.key] ?? "overview");
            }}
          />
          <RouteTabs
            tabs={[
              { key: "overview", label: t("modeling.tabOverview"), to: basePath },
              { key: "form", label: t("modeling.tabCanvas"), to: `${basePath}/form` },
              { key: "flow", label: t("modeling.tabFlowCanvas"), to: `${basePath}/flow` },
              { key: "binding", label: t("modeling.tabBinding"), to: `${basePath}/bindings` },
              { key: "release", label: t("design.modeling.tabRelease"), to: `${basePath}/release` },
              { key: "wizard", label: t("modeling.tabWizard"), to: `${basePath}/wizard` },
            ]}
            activeKey={tab}
            onNavigate={(to) => {
              void navigate({ href: to });
            }}
            ariaLabel={t("modeling.title")}
          />
          <div {...stylex.props(FILL_TABS.has(tab) ? styles.fillBody : styles.scrollBody)}>
            {/* 概览 = plain 路由内容（壳内直渲染）；其余页签 = 子路由 Outlet（C1 接线） */}
            {tab === "overview" ? <ModelingSessionOverview /> : <Outlet />}
          </div>
        </div>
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
      </div>
    </ModelingSessionContext.Provider>
  );
}
