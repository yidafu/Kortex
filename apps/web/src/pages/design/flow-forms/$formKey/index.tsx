// 流程表单七步工作台（R15 §11.2——stepbar 硬锁形态保留，R14-j 同款；同路由同组件）。
// 达标判据 = GET /flow-forms/{formKey} 聚合 readiness[i].ready/reason 直读（当前就绪口径——
// 硬锁解锁位 = 连续就绪前缀；后续步可见但锁定）。「按节点预览」= 独立页深链
// /design/flow-forms/$formKey/preview（§11.5 侧板拆页）。
// current 推导 = 纯派生（URL step 位在解锁域内优先，否则 focusStepOf(readiness)）——
// 步骤状态进 URL（§3.4 ?step=N；validateSearch 无 step 位——href 形态写，strict:false 读）。
// 布局（2026-12-02 视觉收口）：页面级固定视口——标题条 + 步骤条横幅 + 步骤内容区三段；
// 步内布局 = 三栏骨架 StepScaffold（280/1fr/320，滚动权下放各栏——页面级不出滚动条）。
// 标题条承「当前文档」语义：名称 + 版本/类型徽标 + 主操作；步骤条横幅承「旅程」语义。
import { ApiError } from "@kortex/api-client";
import { Button, Empty, KeyCap, LinkButton, Stepbar, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams, useSearch } from "@tanstack/react-router";
import { fmtDateTime } from "../../../../lib/fmt";
import { useFlowForm, isNotImplementedError, type FlowFormDetail } from "../api";
import {
  FLOW_STEP_KEYS,
  STEP_LABEL_KEYS,
  deriveFlowSteps,
  focusStepOf,
  unlockedThroughOf,
  type FlowStepKey,
} from "../session";
import { StepBlocks } from "./steps/step-blocks";
import { StepDispatch } from "./steps/step-dispatch";
import { StepMatrix } from "./steps/step-matrix";
import { StepProcess } from "./steps/step-process";
import { StepStructure } from "./steps/step-structure";
import { StepTableGroup } from "./steps/step-table-group";
import { StepValidate } from "./steps/step-validate";

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    gap: 10,
    height: "calc(100vh - 48px)",
    minWidth: 0,
    overflow: "hidden",
    padding: "12px 24px 16px",
  },
  sessionBar: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    gap: 10,
    minHeight: 40,
    minWidth: 0,
  },
  titleBlock: {
    alignItems: "baseline",
    display: "flex",
    flexShrink: 1,
    gap: 10,
    minWidth: 0,
  },
  title: {
    fontSize: 19,
    fontWeight: 600,
    lineHeight: 1.3,
    margin: 0,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  meta: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    flexShrink: 0,
    fontSize: 12,
    gap: 6,
  },
  dot: { color: "var(--kx-border-2)", fontSize: 11 },
  spacer: { flex: 1 },
  stepBar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexShrink: 0,
    gap: 12,
    minWidth: 0,
    padding: "7px 12px",
  },
  stepNow: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-primary)",
    display: "inline-flex",
    flexShrink: 0,
    fontSize: 12,
    fontWeight: 600,
    gap: 4,
    height: 24,
    paddingInline: 10,
    whiteSpace: "nowrap",
  },
  stepBarMain: { display: "flex", flex: 1, minWidth: 0 },
  lockHint: {
    color: "var(--kx-fg-muted)",
    flexShrink: 0,
    fontSize: 11.5,
    whiteSpace: "nowrap",
    "@media (max-width: 1279px)": { display: "none" },
  },
  stepViewport: { display: "flex", flex: "1 1 0%", minHeight: 0, minWidth: 0 },
});

/** 状态词表 → 徽标色（PUBLISHED 成功 / READY 警告 / DRAFT 中性） */
function statusTone(status: string): "success" | "warning" | "muted" {
  if (status === "PUBLISHED") return "success";
  if (status === "READY") return "warning";
  return "muted";
}

function statusLabel(t: (key: string) => string, status: string): string {
  if (status === "PUBLISHED") return t("flowForms.statusPublished");
  if (status === "READY") return t("flowForms.statusReady");
  return t("flowForms.statusDraft");
}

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
  // 步骤状态进 URL（?step=N，1 基）：仅当 N 落在解锁域（index ≤ unlockedThrough）才采纳——
  // 直链/手输未解锁步不破硬锁（回落派生 current）。strict:false 读（路由 validateSearch 无
  // step 位——C1 接线报告项）；href 形态写避免未注册 search 位类型面。
  const search = useSearch({ strict: false }) as { step?: unknown };
  const unlockedThrough = unlockedThroughOf(readiness);
  const stepRaw =
    typeof search.step === "string" || typeof search.step === "number"
      ? Number(search.step)
      : Number.NaN;
  const stepIndex = Number.isInteger(stepRaw) ? stepRaw - 1 : -1;
  const urlStep =
    stepIndex >= 0 && stepIndex <= unlockedThrough ? (FLOW_STEP_KEYS[stepIndex] ?? null) : null;
  // current 纯派生：URL 无有效步时跟随首个未就绪步（§11.2 空会话自动定位）
  const currentStep: FlowStepKey = urlStep ?? (detail.data != null ? focusStepOf(readiness) : "1");

  const steps = deriveFlowSteps(readiness, currentStep);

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
            <LinkButton tone="muted" onClick={() => void navigate({ to: "/design/flow-forms" })}>
              ← {t("flowForms.wbBackToList")}
            </LinkButton>
          }
        />
      </div>
    );
  }
  // 空响应（代理 5xx 被客户端归一为空体 / 端点返回 null）不得直 cast——避免 error 未置位时崩页
  if (detail.data == null) {
    return (
      <div {...stylex.props(styles.page)}>
        <Empty text={t("flowForms.wbNotFound")} />
      </div>
    );
  }
  const data = detail.data as FlowFormDetail;
  const stepLabel = t(STEP_LABEL_KEYS[currentStep]);
  const canValidate = unlockedThrough >= 6;

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.sessionBar)}>
        <LinkButton tone="muted" onClick={() => void navigate({ to: "/design/flow-forms" })}>
          ← {t("flowForms.wbBackToList")}
        </LinkButton>
        <div {...stylex.props(styles.titleBlock)}>
          <h1 {...stylex.props(styles.title)}>{data.summary.name}</h1>
          <Tag tone={statusTone(data.summary.status)} dot>
            {statusLabel(t, data.summary.status)}
          </Tag>
          {data.summary.latestReleaseVersion != null && (
            <Tag tone="success">
              {t("flowForms.wbRelease", { n: data.summary.latestReleaseVersion })}
            </Tag>
          )}
        </div>
        <div {...stylex.props(styles.meta)}>
          <span {...stylex.props(styles.dot)}>·</span>
          <KeyCap tone="muted">{formKey}</KeyCap>
          <span {...stylex.props(styles.dot)}>·</span>
          <span>
            {data.summary.woTypeCode != null
              ? t("flowForms.wbWoType", { code: data.summary.woTypeCode })
              : t("flowForms.wbNoWoType")}
          </span>
          <span {...stylex.props(styles.dot)}>·</span>
          <span>{t("flowForms.wbUpdatedAt", { at: fmtDateTime(data.summary.updatedAt) })}</span>
        </div>
        <div {...stylex.props(styles.spacer)} />
        <Button
          size="sm"
          onClick={() =>
            void navigate({ to: "/design/flow-forms/$formKey/preview", params: { formKey } })
          }
        >
          {t("flowForms.wbPreview")}
        </Button>
        {currentStep !== "7" && (
          <Button
            size="sm"
            variant="primary"
            disabled={!canValidate}
            onClick={() => void navigate({ href: `/design/flow-forms/${formKey}?step=7` })}
          >
            {t("flowForms.wbGoValidate")}
          </Button>
        )}
      </div>
      <div {...stylex.props(styles.stepBar)}>
        <span {...stylex.props(styles.stepNow)}>
          {t("flowForms.wbStepOf", { n: currentStep, label: stepLabel })}
        </span>
        <div {...stylex.props(styles.stepBarMain)}>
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
            unlockedThrough={unlockedThrough}
            onStepClick={(step) => {
              // 步骤状态进 URL（§3.4 可分享/可回退）——href 形态（validateSearch 无 step 位）
              void navigate({ href: `/design/flow-forms/${formKey}?step=${step.key}` });
            }}
          />
        </div>
        <span {...stylex.props(styles.lockHint)}>{t("flowForms.wbLockHint")}</span>
      </div>
      <div {...stylex.props(styles.stepViewport)}>
        {currentStep === "1" && (
          <StepStructure
            detail={data}
            onGoTables={() => void navigate({ to: "/design/tables" })}
            onCreateTable={() => void navigate({ to: "/design/tables/new" })}
            onNext={
              unlockedThrough >= 1
                ? () => void navigate({ href: `/design/flow-forms/${formKey}?step=2` })
                : undefined
            }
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
            onNext={
              unlockedThrough >= 2
                ? () => void navigate({ href: `/design/flow-forms/${formKey}?step=4` })
                : undefined
            }
          />
        )}
        {currentStep === "4" && (
          <StepProcess
            formKey={formKey}
            detail={data}
            onNext={
              unlockedThrough >= 3
                ? () => void navigate({ href: `/design/flow-forms/${formKey}?step=5` })
                : undefined
            }
          />
        )}
        {currentStep === "5" && <StepMatrix formKey={formKey} detail={data} />}
        {currentStep === "6" && (
          <StepDispatch
            key={formKey}
            formKey={formKey}
            detail={data}
            onNext={
              unlockedThrough >= 5
                ? () => void navigate({ href: `/design/flow-forms/${formKey}?step=7` })
                : undefined
            }
          />
        )}
        {currentStep === "7" && <StepValidate formKey={formKey} detail={data} />}
      </div>
    </div>
  );
}
