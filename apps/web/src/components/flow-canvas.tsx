// 流程画布面板（packages/bpmn mount 边界的应用装配——惰性 chunk）：
// @kortex/bpmn（bpmn-js 数百 KB）仅经 React.lazy(() => import("./flow-canvas")) 拉取，
// 本模块不得进首包；外部 XML 进（draftXml → importXML）、变更回调出（commandStack.changed → dirty）、
// 保存/发布走流程定义端点（PUT /process-definitions/{defKey}/draft + POST …/publish）。
// 属性面板（FlowPropertiesPanel——选中节点 kortex 扩展三卡）双宿主形态：缺省内置右轨（建模会话页签）；
// externalProperties = 宿主自渲染（流程表单工作台步④ 左右布局——属性归右栏侧栏）：内置轨不渲染，
// 会话态经 onSessionChange 上抛，宿主以 FlowNodeProperties 渲染。两形态同 chunk 同载。
import {
  blankProcessXml,
  BpmnModeler,
  exportXml,
  resolveFlowTarget,
  type Modeler,
} from "@kortex/bpmn";
import { ApiError, createKortexClient } from "@kortex/api-client";
import { Button, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { useQueryClient } from "@tanstack/react-query";
import { FlowPropertiesPanel, type SelectedShape } from "./flow-canvas-properties";

// fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）；"/api" = 平台包谓词前缀
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

const styles = stylex.create({
  wrap: {
    display: "flex",
    flexDirection: "column",
    flex: "1 1 auto",
    gap: 8,
    minHeight: 0,
    minWidth: 0,
  },
  framed: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    gap: 0,
  },
  bar: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 8,
  },
  framedBar: {
    borderBottom: "1px solid var(--kx-border)",
    minHeight: 40,
    padding: "6px 16px",
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  title: { fontSize: 13, fontWeight: 600 },
  framedTitle: { fontSize: 14 },
  spacer: { flex: 1 },
  body: { display: "flex", flex: "1 1 0%", gap: 8, minHeight: 0, minWidth: 0 },
  canvas: { display: "flex", flex: "1 1 0%", minHeight: 380, minWidth: 0 },
  framedCanvas: { borderBottomLeftRadius: 9, borderBottomRightRadius: 9 },
  properties: {
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    flex: "0 0 280px",
    maxHeight: 560,
    overflowY: "auto",
    padding: "8px 10px",
  },
});

function messageOf(err: unknown): string {
  return err instanceof ApiError ? `${err.message}（${err.code}）` : String(err);
}

/** 画布会话（externalProperties 宿主的属性面板数据源；卸载复位 = 全空） */
export interface FlowCanvasSession {
  modeler: Modeler | null;
  selected: SelectedShape | null;
}

export type { SelectedShape } from "./flow-canvas-properties";

export interface FlowCanvasProps {
  /** 初始隐藏 bpmn 组件面板（工作台窄画布——避免浮层遮住开始节点；工具条提供切换） */
  defaultPaletteHidden?: boolean;
  /** 宿主自渲染属性位（左右布局宿主——右栏侧栏承载）：不渲染内置属性轨，
   * 会话态（建模器就绪 / 选中变化 / 卸载复位）经 onSessionChange 上抛 */
  externalProperties?: boolean;
  /** 画布会话上抛（externalProperties 宿主：FlowNodeProperties 数据源 + 节点大纲选中联动） */
  onSessionChange?: (session: FlowCanvasSession) => void;
  /** 卡片取景（surface 底 + 边框圆角 10，动作条升卡头）——工作台中区宿主；缺省裸排 */
  framed?: boolean;
  /** 查询失效锚（flow-form 聚合键族） */
  formKey: string;
  /** 流程定义键（draft/publish 端点路径段；画布空白引导模板 process id 同源对齐） */
  defKey: string;
  /** 草稿 XML（GET /flow-forms/{formKey} 投影 processDraft；null = 无草稿 → 引导空白模板） */
  draftXml: string | null;
  /** 草稿乐观锁游标初值（PUT draft CAS 期望值；本会话游标保存成功后自链——40980 兜底他端并发） */
  draftVersionNo: number | null;
  /** 保存成功回传新游标（宿主刷新锚——单向数据流，画布侧零 effect 同步） */
  onDraftSaved?: (nextVersionNo: number) => void;
  /** 建模器就绪上抛（属性面板/测试通道——BpmnModeler onCreated 透传） */
  onModelerReady?: (modeler: Modeler) => void;
}

/**
 * 流程画布（草稿编辑 + 发布）：mount/dispose 生命周期、XML 进、变更出全部收口在
 * @kortex/bpmn BpmnModeler；本面板只做数据链（draftXml ↔ bpmnXml ↔ 端点体）与动作条。
 */
export function FlowCanvas({
  formKey,
  defKey,
  draftXml,
  draftVersionNo,
  onDraftSaved,
  onModelerReady,
  onSessionChange,
  externalProperties = false,
  framed = false,
  defaultPaletteHidden = false,
}: FlowCanvasProps) {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const modelerRef = useRef<Modeler | null>(null);
  // 建模器实例 state（属性轨渲染数据源——渲染期禁读 ref，事件源置 state；ref 留给保存/发布事件处理器）
  const [modeler, setModeler] = useState<Modeler | null>(null);
  // 选中节点（selection.changed 事件源驱动——属性轨数据源；多选取首个图元）
  const [selected, setSelected] = useState<SelectedShape | null>(null);
  // 引导空流程非用户编辑：commandStack.changed 只由用户命令触发（BpmnModeler 测试钉）——
  // dirty 恒起于真实编辑，自动保存不会把引导内容写盘
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [publishing, setPublishing] = useState(false);
  // 本会话 CAS 游标（保存成功回写——连续保存自链；外部游标以 prop 为初值，
  // 他端并发改动由 40980 服务端兜底 + 冲突提示刷新。宿主以 key={formKey} 重挂换会话）
  const [localVersion, setLocalVersion] = useState<number | null>(null);
  const [paletteVisible, setPaletteVisible] = useState(!defaultPaletteHidden);
  const canvasHostRef = useRef<HTMLDivElement | null>(null);
  const effectiveVersion = localVersion ?? draftVersionNo ?? 0;
  // 会话回调最新值留 ref——订阅建于 onCreated 事件回调，闭包不随宿主渲染更新
  const sessionCbRef = useRef(onSessionChange);
  useEffect(() => {
    sessionCbRef.current = onSessionChange;
  });
  // 会话去重游标（导入期 diagram-js 连发空 selection.changed——同态不重复上抛，宿主免无谓重渲染）
  const lastSessionSelectedRef = useRef<SelectedShape | null | undefined>(undefined);
  // 卸载复位：宿主持有的 modeler/选中态随画布销毁失效（换绑重挂 = 新会话，陈旧实例不外泄）
  useEffect(
    () => () => {
      lastSessionSelectedRef.current = undefined;
      sessionCbRef.current?.({ modeler: null, selected: null });
    },
    [],
  );

  const doSave = () => {
    const modeler = modelerRef.current;
    if (modeler === null || saving) return;
    setSaving(true);
    void exportXml(modeler)
      .then((bpmnXml) =>
        client.PUT("/process-definitions/{defKey}/draft", {
          params: { path: { defKey } },
          body: { bpmnXml, draftVersionNo: effectiveVersion },
        }),
      )
      .then(({ data }) => {
        const next = data?.draftVersionNo;
        setDirty(false);
        if (typeof next === "number") {
          setLocalVersion(next);
          onDraftSaved?.(next);
        }
        toast(t("flowForms.s4Saved", { version: next ?? 0 }), "success");
        void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
      })
      .catch((err: unknown) => {
        toast(
          err instanceof ApiError && err.code === 40980
            ? t("flowForms.s4CasConflict")
            : t("flowForms.s4SaveFailed", { message: messageOf(err) }),
          "danger",
        );
      })
      .finally(() => setSaving(false));
  };

  const doPublish = () => {
    const modeler = modelerRef.current;
    if (modeler === null || publishing) return;
    setPublishing(true);
    void exportXml(modeler)
      .then((bpmnXml) =>
        client.POST("/process-definitions/{defKey}/publish", {
          params: { path: { defKey }, header: { "Idempotency-Key": idemKey() } },
          body: { bpmnXml },
        }),
      )
      .then(({ data }) => {
        if (data?.published === true) {
          toast(t("flowForms.s4PublishOk", { version: data.version ?? 0 }), "success");
          void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
        } else {
          const firstError = data?.issues.find((issue) => issue.level === "ERROR");
          toast(
            firstError === undefined
              ? t("flowForms.s4PublishFailed", { message: "unknown" })
              : `${t("flowForms.s4PublishBlocked")}：${firstError.message}`,
            "danger",
          );
        }
      })
      .catch((err: unknown) => {
        toast(t("flowForms.s4PublishFailed", { message: messageOf(err) }), "danger");
      })
      .finally(() => setPublishing(false));
  };

  // 无草稿 → 引导空白模板（process id = defKey 对齐 + isExecutable=true；formKey 预绑发起
  // 节点 formBinding——V2_START_BINDING 首关即过，绑定编辑走属性轨表单绑定卡）。
  // 装载串取挂载时值：保存成功后宿主失效重取会换新 draftXml prop——重导即丢缩放/平移/选中态
  // （右栏属性面板随之塌回空态）；两次保存之间画布是编辑权威，外部变更经刷新页面（重挂）进入
  const [initialXml] = useState(() => draftXml ?? blankProcessXml(defKey, formKey));

  useEffect(() => {
    // bpmn-js 组件面板（.djs-palette）是画布内浮层——窄画布下会遮住开始节点；
    // 由工具条开关控制显示（不做服务端状态，纯视图偏好）。
    const palette = canvasHostRef.current?.querySelector(".djs-palette") as HTMLElement | null;
    if (palette !== null) palette.style.display = paletteVisible ? "" : "none";
  }, [paletteVisible, modeler]);

  return (
    <div {...stylex.props(styles.wrap, framed && styles.framed)}>
      <div {...stylex.props(styles.bar, framed && styles.framedBar)}>
        <span {...stylex.props(styles.title, framed && styles.framedTitle)}>
          {t("flowForms.s4CanvasTitle")}
        </span>
        <Tag tone={dirty ? "warning" : "muted"}>
          {dirty ? t("flowForms.s4Dirty") : t("flowForms.s4Clean")}
        </Tag>
        <span {...stylex.props(styles.muted)}>{defKey}</span>
        <div {...stylex.props(styles.spacer)} />
        <Button size="sm" variant="ghost" onClick={() => setPaletteVisible((prev) => !prev)}>
          {paletteVisible ? t("flowForms.s4PaletteHide") : t("flowForms.s4PaletteShow")}
        </Button>
        <Button size="sm" disabled={saving} onClick={doSave}>
          {t("flowForms.s4SaveDraft")}
        </Button>
        <Button size="sm" variant="primary" disabled={publishing} onClick={doPublish}>
          {t("flowForms.s4Publish")}
        </Button>
      </div>
      <div {...stylex.props(styles.body)}>
        <div ref={canvasHostRef} {...stylex.props(styles.canvas, framed && styles.framedCanvas)}>
          <BpmnModeler
            xml={initialXml}
            onCreated={(modeler) => {
              modelerRef.current = modeler;
              // 外部事件回调（非 effect 兜底 setState——事件源驱动，oxlint set-state-in-effect 无涉）
              modeler.on("commandStack.changed", () => setDirty(true));
              modeler.on("selection.changed", (event: { newSelection: unknown[] }) => {
                const raw = event.newSelection[0] as SelectedShape | undefined;
                // 点连线名选中的是外部标签图元（共享 businessObject 但 id 不同）→ 归一为图元本体：
                // 面板分派与 key 同源，label/连线间来回点选不重挂卡片
                const next = raw === undefined ? null : resolveFlowTarget(raw);
                setSelected(next);
                if (lastSessionSelectedRef.current === next) return;
                lastSessionSelectedRef.current = next;
                sessionCbRef.current?.({ modeler, selected: next });
              });
              setModeler(modeler);
              lastSessionSelectedRef.current = null;
              sessionCbRef.current?.({ modeler, selected: null });
              onModelerReady?.(modeler);
            }}
          />
        </div>
        {!externalProperties && (
          <div {...stylex.props(styles.properties)}>
            {modeler !== null && selected !== null ? (
              <FlowPropertiesPanel
                key={selected.id}
                modeler={modeler}
                element={selected}
                defKey={defKey}
              />
            ) : (
              <span {...stylex.props(styles.muted)}>{t("flowForms.panelEmptyHint")}</span>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

/**
 * 画布属性面板外置形态（externalProperties 宿主的右栏渲染位——会话取自 onSessionChange）。
 * 与 FlowCanvas 同 chunk：宿主惰性引本模块即得，@kortex/bpmn 运行时不进宿主首包。
 * key = 选中元素 id（宿主侧滚动容器随选中复位）由调用方承载。
 */
export function FlowNodeProperties({
  modeler,
  element,
  defKey,
}: {
  modeler: Modeler;
  element: SelectedShape;
  /** 定义键（连线卡服务端 V4 dry-run 用；宿主传绑定态，未绑定 = null → 只留本地校验） */
  defKey?: string | null;
}) {
  return <FlowPropertiesPanel modeler={modeler} element={element} defKey={defKey ?? undefined} />;
}

export default FlowCanvas;
