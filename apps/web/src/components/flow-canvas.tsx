// 流程画布面板（packages/bpmn mount 边界的应用装配——惰性 chunk）：
// @kortex/bpmn（bpmn-js 数百 KB）仅经 React.lazy(() => import("./flow-canvas")) 拉取，
// 本模块不得进首包；外部 XML 进（draftXml → importXML）、变更回调出（commandStack.changed → dirty）、
// 保存/发布走流程定义端点（PUT /process-definitions/{defKey}/draft + POST …/publish）。
import { blankProcessXml, BpmnModeler, exportXml, type Modeler } from "@kortex/bpmn";
import { ApiError, createKortexClient } from "@kortex/api-client";
import { Button, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { useQueryClient } from "@tanstack/react-query";

// fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）；"/api" = 平台包谓词前缀
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

const styles = stylex.create({
  wrap: {
    display: "flex",
    flexDirection: "column",
    gap: 8,
    minHeight: 0,
    minWidth: 0,
  },
  bar: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 8,
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  title: { fontSize: 13, fontWeight: 600 },
  spacer: { flex: 1 },
  canvas: { display: "flex", flex: "1 1 0%", minHeight: 380, minWidth: 0 },
});

function messageOf(err: unknown): string {
  return err instanceof ApiError ? `${err.message}（${err.code}）` : String(err);
}

export interface FlowCanvasProps {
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
}: FlowCanvasProps) {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const modelerRef = useRef<Modeler | null>(null);
  // 引导空流程非用户编辑：commandStack.changed 只由用户命令触发（BpmnModeler 测试钉）——
  // dirty 恒起于真实编辑，自动保存不会把引导内容写盘
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [publishing, setPublishing] = useState(false);
  // 本会话 CAS 游标（保存成功回写——连续保存自链；外部游标以 prop 为初值，
  // 他端并发改动由 40980 服务端兜底 + 冲突提示刷新。宿主以 key={formKey} 重挂换会话）
  const [localVersion, setLocalVersion] = useState<number | null>(null);
  const effectiveVersion = localVersion ?? draftVersionNo ?? 0;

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

  // 无草稿 → 引导空白模板（process id = defKey 对齐 + isExecutable=true——保存即可过发布校验）
  const initialXml = draftXml ?? blankProcessXml(defKey);

  return (
    <div {...stylex.props(styles.wrap)}>
      <div {...stylex.props(styles.bar)}>
        <span {...stylex.props(styles.title)}>{t("flowForms.s4CanvasTitle")}</span>
        <Tag tone={dirty ? "warning" : "muted"}>
          {dirty ? t("flowForms.s4Dirty") : t("flowForms.s4Clean")}
        </Tag>
        <span {...stylex.props(styles.muted)}>{defKey}</span>
        <div {...stylex.props(styles.spacer)} />
        <Button size="sm" disabled={saving} onClick={doSave}>
          {t("flowForms.s4SaveDraft")}
        </Button>
        <Button size="sm" variant="primary" disabled={publishing} onClick={doPublish}>
          {t("flowForms.s4Publish")}
        </Button>
      </div>
      <div {...stylex.props(styles.canvas)}>
        <BpmnModeler
          xml={initialXml}
          onCreated={(modeler) => {
            modelerRef.current = modeler;
            // 外部事件回调（非 effect 兜底 setState——事件源驱动，oxlint set-state-in-effect 无涉）
            modeler.on("commandStack.changed", () => setDirty(true));
            onModelerReady?.(modeler);
          }}
        />
      </div>
    </div>
  );
}

export default FlowCanvas;
