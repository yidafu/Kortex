// 流程表单七步工作台（R15 §11.2——stepbar 硬锁形态保留，R14-j 同款；同路由同组件）。
// 达标判据 = GET /flow-forms/{formKey} 聚合 readiness[i].ready/reason 直读（当前就绪口径——
// 硬锁解锁位 = 连续就绪前缀；后续步可见但锁定）。按节点预览侧板 = 右挂 aside（§11.5 壳先落）。
// current 推导 = 纯派生（userStep ?? focusStepOf(readiness)）——无 effect / 无渲染期 setState。
import { ApiError } from "@kortex/api-client";
import { Empty, KeyCap, Stepbar, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useFlowForm, isNotImplementedError, type FlowFormDetail } from "../api";
import {
  deriveFlowSteps,
  focusStepOf,
  unlockedThroughOf,
  type FlowStepKey,
  type NodeBindingLike,
} from "../session";
import { StepBlocks } from "./steps/step-blocks";
import { StepDispatch } from "./steps/step-dispatch";
import { StepMatrix } from "./steps/step-matrix";
import { StepProcess } from "./steps/step-process";
import { StepStructure } from "./steps/step-structure";
import { StepTableGroup } from "./steps/step-table-group";
import { StepValidate } from "./steps/step-validate";
import { PreviewPanel } from "./preview-panel";

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    height: "calc(100vh - 48px)",
    minWidth: 0,
    overflow: "hidden",
    padding: 16,
  },
  sessionBar: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    flexWrap: "wrap",
    gap: 10,
  },
  back: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    padding: 0,
  },
  title: { fontSize: 14, fontWeight: 600 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
  body: { display: "flex", flex: "1 1 0%", gap: 12, minHeight: 0 },
  main: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    minWidth: 0,
  },
  stepScroll: { flex: "1 1 0%", minHeight: 0, overflowY: "auto" },
  previewAside: { display: "flex", flexShrink: 0, flexDirection: "column", width: 360 },
});

const backLinkStyle = {
  backgroundColor: "transparent",
  borderStyle: "none",
  color: "var(--kx-primary)",
  cursor: "pointer",
  fontFamily: "var(--kx-font-sans)",
  fontSize: 12.5,
  padding: 0,
  textDecoration: "underline",
} as const;

/** 参数路由包装（routes.ts 消费；工作台本体接收显式 formKey——测试渲染免 Router 上下文） */
export function FlowFormWorkbenchPage() {
  const { formKey } = useParams({ from: "/design/flow-forms/$formKey" });
  return <FlowFormWorkbench formKey={formKey} />;
}

export function FlowFormWorkbench({ formKey }: { formKey: string }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const detail = useFlowForm(formKey);
  const readiness = detail.data?.readiness ?? [];
  // current 纯派生：用户未点步时跟随首个未就绪步（§11.2 空会话自动定位）；点步后以用户为准
  const [userStep, setUserStep] = useState<FlowStepKey | null>(null);
  const currentStep: FlowStepKey = userStep ?? (detail.data != null ? focusStepOf(readiness) : "1");
  const [previewOpen, setPreviewOpen] = useState(false);

  const steps = deriveFlowSteps(readiness, currentStep);
  const userTaskNodes: NodeBindingLike[] = (detail.data?.nodeBindings ?? []).filter(
    (node) => node.nodeType === "userTask",
  );

  if (detail.isLoading) {
    return (
      <div {...stylex.props(styles.page)}>
        <Empty text={t("flowForms.wbLoading")} />
      </div>
    );
  }
  if (detail.error !== null) {
    const notFound = detail.error instanceof ApiError && detail.error.httpStatus === 404;
    return (
      <div {...stylex.props(styles.page)}>
        <Empty
          text={
            notFound
              ? t("flowForms.wbNotFound")
              : isNotImplementedError(detail.error)
                ? t("flowForms.notImplementedBanner")
                : t("flowForms.wbDetailFailed", {
                    message:
                      detail.error instanceof ApiError
                        ? `${detail.error.message}（${detail.error.code}）`
                        : String(detail.error),
                  })
          }
          action={
            <button
              type="button"
              style={backLinkStyle}
              onClick={() => void navigate({ to: "/design/flow-forms" })}
            >
              ← {t("flowForms.wbBackToList")}
            </button>
          }
        />
      </div>
    );
  }
  const data = detail.data as FlowFormDetail;

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.sessionBar)}>
        <button
          type="button"
          {...stylex.props(styles.back)}
          onClick={() => void navigate({ to: "/design/flow-forms" })}
        >
          ← {t("flowForms.wbBackToList")}
        </button>
        <span {...stylex.props(styles.title)}>{data.summary.name}</span>
        <KeyCap tone="violet">{formKey}</KeyCap>
        <Tag tone="muted">{data.summary.status}</Tag>
        <Tag tone="primary">{t("flowForms.wbStepBadge", { n: currentStep })}</Tag>
        <div {...stylex.props(styles.spacer)} />
        <span {...stylex.props(styles.muted)}>{t("flowForms.wbLockHint")}</span>
        <button type="button" {...stylex.props(styles.back)} onClick={() => setPreviewOpen(true)}>
          {t("flowForms.wbPreview")}
        </button>
      </div>
      <Stepbar
        ariaLabel={t("flowForms.title")}
        steps={steps.map((step) => ({
          key: step.key,
          label: t(step.labelKey),
          state: step.state,
          blockedHint:
            step.reason !== undefined
              ? t("flowForms.stepNotReady", { reason: step.reason })
              : t("flowForms.wbLockHint"),
        }))}
        mode="wizard"
        unlockedThrough={unlockedThroughOf(readiness)}
        onStepClick={(step) => {
          setUserStep(step.key as FlowStepKey);
        }}
      />
      <div {...stylex.props(styles.body)}>
        <div {...stylex.props(styles.main)}>
          <div {...stylex.props(styles.stepScroll)}>
            {currentStep === "1" && (
              <StepStructure
                detail={data}
                onGoTables={() => void navigate({ to: "/design/tables" })}
              />
            )}
            {currentStep === "2" && <StepTableGroup formKey={formKey} detail={data} />}
            {currentStep === "3" && (
              <StepBlocks
                formKey={formKey}
                detail={data}
                onOpenDesigner={() =>
                  void navigate({ to: "/design/forms/$formKey", params: { formKey } })
                }
              />
            )}
            {currentStep === "4" && <StepProcess formKey={formKey} detail={data} />}
            {currentStep === "5" && <StepMatrix formKey={formKey} detail={data} />}
            {currentStep === "6" && <StepDispatch formKey={formKey} detail={data} />}
            {currentStep === "7" && <StepValidate formKey={formKey} detail={data} />}
          </div>
        </div>
        {previewOpen && (
          <div {...stylex.props(styles.previewAside)}>
            <PreviewPanel
              formKey={formKey}
              nodes={userTaskNodes}
              onClose={() => {
                setPreviewOpen(false);
              }}
            />
          </div>
        )}
      </div>
    </div>
  );
}
