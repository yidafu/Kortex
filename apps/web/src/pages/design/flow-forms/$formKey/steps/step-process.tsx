// 步④ 流程图（R15 一期档——左右双栏：左 = BPMN 画布满幅〔属性轨外置，2026-12-05 用户裁定〕·
// 右 = 侧栏〔属性卡（有选中 = 节点属性；无选中 = 流程配置）→ 节点大纲 → 流程绑定 → 本步达标〕+ 绑定/创建流程双模式表单
// （PUT /flow-forms/{formKey}/process 真端点；绑定 = 下拉选既有定义 createIfAbsent=false，
// 创建 = 键/名称输入 createIfAbsent=true——2026-11-25 用户裁定拆分；键格式与后端 ensureDefinition 同门 kebab-case）。
// 画布 / 外置属性面板 = packages/bpmn mount 边界的同族惰性 chunk（bpmn-js 不进首包）；画布会话
// （建模器 + 选中态）经 onSessionChange 上抛——右栏「节点属性」渲染源 + 节点大纲选中联动（点行 = 画布定位选中）。
// 已绑定态：绑定/创建表单收起（1:1 守卫下必然 42201）只留解绑出口（DELETE 端点，已发布 40927 拒——2026-11-26）。
import { ApiError } from "@kortex/api-client";
import { Button, Input, KeyCap, ListRow, Panel, Segmented, Select, Tag, toast } from "@kortex/ui";
import type { FlowCanvasSession } from "@kortex/flow-canvas";
import * as stylex from "@stylexjs/stylex";
import { useQueryClient } from "@tanstack/react-query";
import { Suspense, lazy, useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { flowCanvasApi } from "@/lib/flow-canvas-api";
import {
  isNotImplementedError,
  useProcessLinkMutation,
  useProcessUnlinkMutation,
  type FlowFormDetail,
} from "../../api";
import { readinessMap } from "../../session";
import { useProcessDefinitions } from "../../../processes/api";
import { ReadinessCard, RailEmpty, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

// 画布 + 外置属性面板惰性 chunk（@kortex/flow-canvas 两出口——React.lazy 边界 + rolldown 自动分包）
const FlowCanvas = lazy(() => import("@kortex/flow-canvas"));
const FlowNodeProperties = lazy(() =>
  import("@kortex/flow-canvas").then((module) => ({ default: module.FlowNodeProperties })),
);

/** 定义键 kebab-case（后端 ProcessDraftService.PROCESS_DEF_KEY_PATTERN 同门——下拉过滤坏键 +
 * 创建输入即时校验双消费；引擎键 = XML process id，CJK 键画布必炸） */
const DEF_KEY_PATTERN = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;

type LinkMode = "bind" | "create";

/** bpmn-js 服务最小面（结构化类型——宿主不引 @kortex/bpmn 运行时，实例经画布会话间接持有） */
interface ElementRegistryPort {
  get(id: string): unknown;
}
interface SelectionPort {
  select(element: unknown): void;
}
interface CanvasPort {
  scrollToElement(element: unknown): void;
}

/** 属性卡头上下文：元素名优先（bpmn name），无名回落元素 id */
function elementLabel(element: { id: string; businessObject: { $type: string } }): string {
  const name = (element.businessObject as { name?: unknown }).name;
  return typeof name === "string" && name !== "" ? name : element.id;
}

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
  errorBanner: { borderColor: "var(--kx-danger)", color: "var(--kx-danger)", marginBottom: 12 },
  placeholder: {
    alignItems: "center",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "dashed",
    borderWidth: 1,
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    justifyContent: "center",
    padding: 16,
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  danger: { color: "var(--kx-danger)", fontSize: 12 },
  formCol: { display: "flex", flexDirection: "column", gap: 8 },
  fieldRow: { alignItems: "center", display: "flex", gap: 8 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  actionRow: { alignItems: "center", display: "flex", gap: 8, justifyContent: "flex-end" },
  canvasWrap: { display: "flex", flex: "1 1 0%", flexDirection: "column", minHeight: 0 },
  empty: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "dashed",
    borderWidth: 1,
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 10,
    justifyContent: "center",
    minHeight: 320,
    padding: 28,
    textAlign: "center",
  },
  emptyIcon: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary-soft)",
    borderRadius: 999,
    color: "var(--kx-primary)",
    display: "inline-flex",
    fontSize: 20,
    height: 48,
    justifyContent: "center",
    width: 48,
  },
  emptyTitle: { fontSize: 16, fontWeight: 600, margin: 0 },
  emptyDesc: {
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
    lineHeight: 1.65,
    margin: 0,
    maxWidth: 460,
  },
  guide: { display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "center", marginTop: 4 },
  guideStep: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    display: "inline-flex",
    fontSize: 12,
    gap: 6,
    padding: "4px 10px",
  },
  guideNo: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary)",
    borderRadius: 999,
    color: "var(--kx-primary-fg)",
    display: "inline-flex",
    fontSize: 10,
    fontWeight: 700,
    height: 16,
    justifyContent: "center",
    width: 16,
  },
  // 属性卡体：限高内滚（三卡全展 ≈ 900px——不设限即把大纲/绑定/达标全挤出侧栏视口）；
  // key = 选中元素 id → 换节点即回顶
  propsScroll: {
    maxHeight: "min(560px, calc(100vh - 440px))",
    overflowY: "auto",
    padding: "0 16px 4px",
  },
  outlineHint: { color: "var(--kx-fg-muted)", fontSize: 11.5, padding: "2px 4px 0" },
  nodeMain: { display: "flex", flexDirection: "column", gap: 1, minWidth: 0 },
  nodeName: { fontSize: 12.5 },
  nodeKey: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  footer: { alignItems: "center", display: "flex", gap: 10, paddingTop: 10 },
  spacer: { flex: 1 },
});

export function StepProcess({
  formKey,
  detail,
  onNext,
}: {
  formKey: string;
  detail: FlowFormDetail;
  onNext?: () => void;
}) {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const link = useProcessLinkMutation(formKey);
  const unlink = useProcessUnlinkMutation(formKey);
  const [mode, setMode] = useState<LinkMode>("bind");
  const [defKey, setDefKey] = useState("");
  const [name, setName] = useState("");
  const [selectedDefKey, setSelectedDefKey] = useState("");
  const [linkError, setLinkError] = useState<string | null>(null);
  // 画布会话（FlowCanvas 上抛：建模器就绪 / 选中变化 / 卸载复位——右栏属性面板与大纲联动的唯一数据源）
  const [session, setSession] = useState<FlowCanvasSession>({ modeler: null, selected: null });
  const railRef = useRef<HTMLDivElement | null>(null);
  const propsPanelRef = useRef<HTMLDivElement | null>(null);
  const readiness = readinessMap(detail.readiness);
  const step4 = readiness["4"];
  /** 画布保存/发布后刷新 flow-form 聚合（就绪态与草稿投影随之更新——失效归宿主，画布不感知查询缓存） */
  const refreshFlowForm = () => {
    void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
  };
  const nodes = detail.nodeBindings;
  const boundDefKey = detail.summary.processDefKey;
  // 绑定下拉数据源（首页 200 条覆盖一期量级；DELETED 与坏键定义排除——坏键绑定即画布死局）
  const defs = useProcessDefinitions(1, 200);
  const defOptions = (defs.data?.items ?? [])
    .filter((d) => d.status !== "DELETED" && DEF_KEY_PATTERN.test(d.defKey))
    .map((d) => ({ value: d.defKey, label: `${d.name}（${d.defKey}）` }));
  const defsEmpty = defs.data != null && defOptions.length === 0;
  const defKeyValid = DEF_KEY_PATTERN.test(defKey.trim());

  const canvasUsable = boundDefKey == null || DEF_KEY_PATTERN.test(boundDefKey);
  const canvasShown = boundDefKey != null && canvasUsable;
  const selected = session.selected;

  // 选中变化 → 属性卡头若被滚出侧栏视口则回滚到顶（点选节点必见其属性；仍可见时不动，
  // 不打扰用户在下方面板的阅读位置）
  useEffect(() => {
    if (session.selected === null) return;
    const rail = railRef.current;
    const panel = propsPanelRef.current;
    if (rail === null || panel === null) return;
    if (panel.getBoundingClientRect().top < rail.getBoundingClientRect().top) rail.scrollTop = 0;
  }, [session.selected]);

  /** 节点大纲行 → 画布选中并滚入视口。nodeKey = BPMN 元素 id（后端 userTask 投影键）；
   * 草稿演进中节点已删 = 投影陈旧，静默 no-op（存草稿后投影自愈） */
  const focusNode = (nodeKey: string) => {
    const modeler = session.modeler;
    if (modeler === null) return;
    const element = modeler.get<ElementRegistryPort>("elementRegistry", true).get(nodeKey);
    if (element === undefined) return;
    modeler.get<SelectionPort>("selection", true).select(element);
    modeler.get<CanvasPort>("canvas", true).scrollToElement(element);
  };

  const doLink = (body: {
    processDefKey: string;
    name: string | null;
    createIfAbsent: boolean;
  }) => {
    setLinkError(null);
    link.mutate(body, {
      onSuccess: () => {
        toast(t("flowForms.s4Linked"), "success");
        setMode("bind");
        setSelectedDefKey("");
        setDefKey("");
        setName("");
      },
      onError: (err) => {
        setLinkError(
          isNotImplementedError(err)
            ? t("flowForms.notImplementedBanner")
            : t("flowForms.s4LinkFailed", {
                message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
              }),
        );
      },
    });
  };

  const userTaskCount = nodes.filter((node) => node.nodeType === "userTask").length;
  const checks = [
    {
      label: t("flowForms.s4CheckBound"),
      state: boundDefKey != null ? ("ok" as const) : ("bad" as const),
      hint: boundDefKey ?? t("flowForms.s4CheckBoundHint"),
    },
    {
      label: t("flowForms.s4CheckKey"),
      state: canvasUsable ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s4CheckKeyHint"),
    },
    {
      label: t("flowForms.s4CheckNodes"),
      state: userTaskCount > 0 ? ("ok" as const) : ("warn" as const),
      hint: t("flowForms.s4CheckNodesHint", { count: userTaskCount }),
    },
  ];

  const doUnlink = () => {
    setLinkError(null);
    unlink.mutate(undefined, {
      onSuccess: () => {
        toast(t("flowForms.s4Unlinked"), "success");
        setMode("bind");
        setSelectedDefKey("");
        setDefKey("");
        setName("");
      },
      onError: (err) => {
        setLinkError(
          isNotImplementedError(err)
            ? t("flowForms.notImplementedBanner")
            : t("flowForms.s4UnlinkFailed", {
                message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
              }),
        );
      },
    });
  };

  return (
    <StepScaffold
      rightRef={railRef}
      banner={
        <>
          {!step4.ready && (
            <div {...stylex.props(styles.banner)}>
              {t("flowForms.stepNotReady", { reason: step4.reason })}
            </div>
          )}
          {linkError !== null && <div {...stylex.props(styles.errorBanner)}>{linkError}</div>}
        </>
      }
      center={
        <>
          <StepIntro
            step={4}
            title={t("flowForms.s4Title")}
            description={t("flowForms.s4Purpose")}
            actions={
              <Tag tone={boundDefKey != null ? "success" : "muted"} dot>
                {boundDefKey != null ? t("flowForms.s4BoundTag") : t("flowForms.s4NoProcess")}
              </Tag>
            }
          />
          <div {...stylex.props(styles.canvasWrap)}>
            {boundDefKey == null ? (
              <div {...stylex.props(styles.empty)}>
                <span {...stylex.props(styles.emptyIcon)} aria-hidden="true">
                  ⤳
                </span>
                <h3 {...stylex.props(styles.emptyTitle)}>{t("flowForms.s4EmptyTitle")}</h3>
                <p {...stylex.props(styles.emptyDesc)}>{t("flowForms.s4CanvasEmpty")}</p>
                <div {...stylex.props(styles.guide)}>
                  {["flowForms.s4Guide1", "flowForms.s4Guide2", "flowForms.s4Guide3"].map(
                    (key, index) => (
                      <span key={key} {...stylex.props(styles.guideStep)}>
                        <span {...stylex.props(styles.guideNo)}>{index + 1}</span>
                        {t(key)}
                      </span>
                    ),
                  )}
                </div>
                <div {...stylex.props(styles.actionRow)}>
                  <Button
                    size="sm"
                    onClick={() => {
                      setMode("bind");
                    }}
                  >
                    {t("flowForms.s4ModeBind")}
                  </Button>
                  <Button
                    size="sm"
                    variant="primary"
                    onClick={() => {
                      setMode("create");
                    }}
                  >
                    {t("flowForms.s4ModeCreate")}
                  </Button>
                </div>
              </div>
            ) : !canvasUsable ? (
              <div {...stylex.props(styles.placeholder)}>
                <span {...stylex.props(styles.danger)}>
                  {t("flowForms.s4BadDefKey", { key: boundDefKey })}
                </span>
              </div>
            ) : (
              <Suspense
                fallback={
                  <div {...stylex.props(styles.placeholder)}>
                    <span {...stylex.props(styles.muted)}>{t("flowForms.s4CanvasLoading")}</span>
                  </div>
                }
              >
                <FlowCanvas
                  key={`${formKey}:${boundDefKey}`}
                  api={flowCanvasApi}
                  formKey={formKey}
                  defKey={boundDefKey}
                  draftXml={detail.processDraft ?? null}
                  draftVersionNo={detail.processDraftVersionNo ?? null}
                  defaultPaletteHidden
                  framed
                  externalProperties
                  onDraftSaved={refreshFlowForm}
                  onPublished={refreshFlowForm}
                  onSessionChange={setSession}
                />
              </Suspense>
            )}
          </div>
        </>
      }
      centerFooter={
        <div {...stylex.props(styles.footer)}>
          <span {...stylex.props(styles.muted)}>{t("flowForms.s4FooterHint")}</span>
          <div {...stylex.props(styles.spacer)} />
          {onNext !== undefined && (
            <Button variant="primary" size="sm" disabled={!step4.ready} onClick={onNext}>
              {t("flowForms.s4Next")} →
            </Button>
          )}
        </div>
      }
      right={
        <>
          {canvasShown && (
            <>
              <div ref={propsPanelRef}>
                <Panel
                  title={
                    selected !== null
                      ? t("flowForms.s4NodeProps")
                      : t("flowForms.panelProcessConfig")
                  }
                  hint={selected !== null ? elementLabel(selected) : undefined}
                  flush
                >
                  <div key={selected?.id ?? "process"} {...stylex.props(styles.propsScroll)}>
                    {session.modeler !== null ? (
                      <Suspense fallback={<RailEmpty text={t("flowForms.s4CanvasLoading")} />}>
                        <FlowNodeProperties
                          modeler={session.modeler}
                          element={selected}
                          defKey={boundDefKey}
                          api={flowCanvasApi}
                        />
                      </Suspense>
                    ) : (
                      <RailEmpty text={t("flowForms.s4CanvasLoading")} />
                    )}
                  </div>
                </Panel>
              </div>
              <Panel
                title={t("flowForms.s4NodeOutline")}
                hint={t("flowForms.s4NodeCount", { count: nodes.length })}
              >
                {nodes.length === 0 ? (
                  <RailEmpty text={t("flowForms.s4OutlineEmpty")} />
                ) : (
                  <>
                    {nodes.map((node) => {
                      const active = selected?.id === node.nodeKey;
                      return (
                        <ListRow
                          key={node.nodeKey}
                          selected={active}
                          onClick={() => focusNode(node.nodeKey)}
                        >
                          <Tag tone={node.nodeType === "userTask" ? "primary" : "muted"}>
                            {node.nodeType === "userTask"
                              ? t("flowForms.s4UserTask")
                              : node.nodeType}
                          </Tag>
                          <span {...stylex.props(styles.nodeMain)}>
                            <span {...stylex.props(styles.nodeName)}>{node.nodeName ?? "—"}</span>
                            <span {...stylex.props(styles.nodeKey)}>{node.nodeKey}</span>
                          </span>
                          {node.nodeType !== "startEvent" && (
                            <span {...stylex.props(styles.muted)}>
                              {node.blocks.length} {t("flowForms.s3BlocksUnit")}
                            </span>
                          )}
                        </ListRow>
                      );
                    })}
                    <div {...stylex.props(styles.outlineHint)}>{t("flowForms.s4OutlineHint")}</div>
                  </>
                )}
              </Panel>
            </>
          )}
          <Panel
            title={boundDefKey != null ? t("flowForms.s4LinkTitleBound") : t("flowForms.s4Link")}
            hint={boundDefKey ?? undefined}
          >
            {boundDefKey != null ? (
              <div {...stylex.props(styles.fieldRow)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4BoundProcess")}</span>
                <KeyCap tone="violet">{boundDefKey}</KeyCap>
              </div>
            ) : (
              <div {...stylex.props(styles.muted)}>{t("flowForms.s4NoProcess")}</div>
            )}
            {boundDefKey != null ? (
              // 已绑定态：1:1 守卫下绑定/创建必然 42201——收起表单，只留解绑出口（换绑前必经步）
              <div {...stylex.props(styles.formCol)} style={{ marginTop: 8 }}>
                <span {...stylex.props(styles.muted)}>{t("flowForms.s4UnlinkHint")}</span>
                <div {...stylex.props(styles.actionRow)}>
                  <Button variant="danger" size="sm" disabled={unlink.isPending} onClick={doUnlink}>
                    {t("flowForms.s4UnlinkBtn")}
                  </Button>
                </div>
              </div>
            ) : (
              <div {...stylex.props(styles.formCol)} style={{ marginTop: 8 }}>
                <Segmented
                  value={mode}
                  onChange={setMode}
                  options={[
                    { value: "bind", label: t("flowForms.s4ModeBind") },
                    { value: "create", label: t("flowForms.s4ModeCreate") },
                  ]}
                  ariaLabel={t("flowForms.s4Link")}
                />
                {mode === "bind" ? (
                  <>
                    <Select
                      value={selectedDefKey}
                      onChange={setSelectedDefKey}
                      options={defOptions}
                      placeholder={t("flowForms.s4DefPlaceholder")}
                      ariaLabel={t("flowForms.s4DefKey")}
                    />
                    {defsEmpty && (
                      <span {...stylex.props(styles.muted)}>{t("flowForms.s4NoDefs")}</span>
                    )}
                    <div {...stylex.props(styles.actionRow)}>
                      <Button
                        variant="primary"
                        size="sm"
                        disabled={selectedDefKey === "" || link.isPending}
                        onClick={() =>
                          doLink({
                            processDefKey: selectedDefKey,
                            name: null,
                            createIfAbsent: false,
                          })
                        }
                      >
                        {t("flowForms.s4BindBtn")}
                      </Button>
                    </div>
                  </>
                ) : (
                  <>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4DefKey")}</span>
                    <Input
                      value={defKey}
                      onChange={setDefKey}
                      mono
                      invalid={defKey.trim() !== "" && !defKeyValid}
                      ariaLabel={t("flowForms.s4DefKey")}
                    />
                    <span {...stylex.props(defKeyValid ? styles.fieldLabel : styles.danger)}>
                      {defKey.trim() === "" || defKeyValid
                        ? t("flowForms.s4DefKeyHint")
                        : t("flowForms.s4DefKeyInvalid")}
                    </span>
                    <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4DefName")}</span>
                    <Input value={name} onChange={setName} ariaLabel={t("flowForms.s4DefName")} />
                    <div {...stylex.props(styles.actionRow)}>
                      <Button
                        variant="primary"
                        size="sm"
                        disabled={defKey.trim() === "" || !defKeyValid || link.isPending}
                        onClick={() =>
                          doLink({
                            processDefKey: defKey.trim(),
                            name: name.trim() === "" ? null : name.trim(),
                            createIfAbsent: true,
                          })
                        }
                      >
                        {t("flowForms.s4CreateBtn")}
                      </Button>
                    </div>
                  </>
                )}
              </div>
            )}
          </Panel>
          <ReadinessCard ready={step4.ready} reason={step4.reason} checks={checks} />
        </>
      }
    />
  );
}
