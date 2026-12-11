// 步⑦ 校验与发布（validate/publish 后端 R15-4 已落位：Fix H 接真
// 运行校验 = POST /flow-forms/{formKey}/validate 报告就地呈现；发布 = POST …/publish
// 幂等键联合发布，成功 toast 版本三元 + 失效 readiness/台账，失败 toast（422 明细走校验报告）。
// 2026-12-02 布局收口：中=发布检查 + 校验报告；右=本步达标 / 版本与快照 / 联合发布。
import { ApiError } from "@kortex/api-client";
import { Button, Empty, KeyCap, Panel, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useQueryClient } from "@tanstack/react-query";
import {
  useFlowFormReleaseDetail,
  useFlowFormReleases,
  usePublishMutation,
  useValidateMutation,
  type FlowFormDetail,
} from "../../api";
import { issuesFromReadiness, readinessMap, type IssueLike } from "../../session";
import { IssueList } from "../components/issue-list";
import { StepIntro, type StepCheck } from "./step-chrome";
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
  toolRow: { alignItems: "center", display: "flex", gap: 8 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  summary: { display: "grid", gap: 8, gridTemplateColumns: "repeat(3, minmax(0, 1fr))" },
  contentGrid: { display: "grid", gap: 8, gridTemplateColumns: "repeat(4, minmax(0, 1fr))" },
  tile: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 2,
    padding: "9px 10px",
  },
  tileLabel: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  tileValue: { fontSize: 18, fontWeight: 600, lineHeight: 1.2 },
  issueWrap: { display: "flex", flexDirection: "column", gap: 8 },
  checkRow: {
    alignItems: "center",
    borderBottom: "1px dashed var(--kx-border)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    padding: "7px 0",
    ":last-child": { borderBottomStyle: "none" },
  },
  checkName: { minWidth: 0 },
  ok: { color: "var(--kx-success)" },
  bad: { color: "var(--kx-danger)" },
  warn: { color: "var(--kx-warning)" },
  releaseRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12,
    gap: 8,
    padding: "7px 2px",
    ":last-child": { borderBottomStyle: "none" },
  },
  releaseVersion: { fontFamily: "var(--kx-font-mono)", fontWeight: 600 },
  releaseMeta: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  publishBox: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 12px",
  },
  publishTitle: { fontSize: 13, fontWeight: 600 },
  footer: { alignItems: "center", display: "flex", gap: 10, paddingTop: 4 },
  spacer: { flex: 1 },
});

function messageOf(err: unknown): string {
  return err instanceof ApiError ? `${err.message}（${err.code}）` : String(err);
}

export function StepValidate({ formKey, detail }: { formKey: string; detail: FlowFormDetail }) {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const releases = useFlowFormReleases(formKey);
  const latestRelease = useFlowFormReleaseDetail(
    formKey,
    detail.summary.latestReleaseVersion ?? null,
  );
  const workOrderRule = latestRelease.data?.woDispatchRef;
  const validate = useValidateMutation(formKey);
  const publish = usePublishMutation(formKey);
  // 校验报告就地呈现（运行前 = readiness 派生过渡；运行后 = 端点报告全量覆盖）
  const [report, setReport] = useState<readonly IssueLike[] | null>(null);
  const [reportSummary, setReportSummary] = useState<string>("");
  const readiness = readinessMap(detail.readiness);
  const step7 = readiness["7"];
  const derivedIssues = issuesFromReadiness(detail.readiness);
  const releaseRows = releases.data?.items ?? [];
  const issues = report ?? derivedIssues;
  const errorCount = issues.filter((issue) => issue.severity === "ERROR").length;
  const warnCount = issues.filter((issue) => issue.severity !== "ERROR").length;

  const doValidate = () => {
    validate.mutate(undefined, {
      onSuccess: (data) => {
        setReport(data?.issues ?? []);
        setReportSummary(data?.summary ?? "");
      },
      onError: (err) => {
        toast(t("flowForms.s7ValidateFailed", { message: messageOf(err) }), "danger");
      },
    });
  };

  const doPublish = () => {
    publish.mutate(undefined, {
      onSuccess: (result) => {
        toast(
          t("flowForms.s7PublishOk", {
            release: result?.releaseVersion ?? "?",
            formVersion: result?.formVersion ?? "?",
            processVersion: result?.processVersion ?? "?",
          }),
          "success",
        );
        void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
        void qc.invalidateQueries({ queryKey: ["flow-form-releases", formKey] });
      },
      onError: (err) => {
        toast(t("flowForms.s7PublishFailed", { message: messageOf(err) }), "danger");
      },
    });
  };

  const checks: StepCheck[] = [
    {
      label: t("flowForms.s7CheckForm"),
      state:
        readiness["1"].ready && readiness["2"].ready && readiness["3"].ready
          ? ("ok" as const)
          : ("bad" as const),
      hint: t("flowForms.s7CheckFormHint"),
    },
    {
      label: t("flowForms.s7CheckFlow"),
      state: readiness["4"].ready ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s7CheckFlowHint"),
    },
    {
      label: t("flowForms.s7CheckBinding"),
      state: readiness["5"].ready ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s7CheckBindingHint"),
    },
    {
      label: t("flowForms.s7CheckDispatch"),
      state: readiness["6"].ready ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s7CheckDispatchHint"),
    },
    {
      label: t("flowForms.s7CheckIssues"),
      state: errorCount === 0 ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s7CheckIssuesHint", { errors: errorCount, warns: warnCount }),
    },
  ];

  const nextRelease = (detail.summary.latestReleaseVersion ?? 0) + 1;

  return (
    <StepScaffold
      banner={
        !step7.ready ? (
          <div {...stylex.props(styles.banner)}>
            {t("flowForms.stepNotReady", { reason: step7.reason })}
          </div>
        ) : step7.note ? (
          // 就绪 ≠ 终态：已联合发布但表单草稿比发布态更新（判据在服务端，前端只如实投影）
          <div {...stylex.props(styles.banner)}>
            {t("flowForms.stepReadyNote", { note: step7.note })}
          </div>
        ) : undefined
      }
      center={
        <>
          <StepIntro
            step={7}
            title={t("flowForms.s7Title")}
            description={t("flowForms.s7Purpose")}
            actions={
              <Button size="sm" disabled={validate.isPending} onClick={doValidate}>
                {t("flowForms.s7RunValidate")}
              </Button>
            }
          />
          <Panel title={t("flowForms.s7ChecksTitle")} hint={t("flowForms.s7ChecksHint")}>
            {checks.map((check) => (
              <div key={check.label} {...stylex.props(styles.checkRow)}>
                <span
                  aria-hidden="true"
                  {...stylex.props(
                    check.state === "ok"
                      ? styles.ok
                      : check.state === "warn"
                        ? styles.warn
                        : styles.bad,
                  )}
                >
                  {check.state === "ok" ? "✓" : check.state === "warn" ? "!" : "×"}
                </span>
                <span {...stylex.props(styles.checkName)}>{check.label}</span>
                <span {...stylex.props(styles.spacer)} />
                <span {...stylex.props(styles.muted)}>{check.hint}</span>
              </div>
            ))}
          </Panel>
          <Panel
            title={t("flowForms.s7ReportTitle")}
            actions={
              <div {...stylex.props(styles.toolRow)}>
                {reportSummary !== "" && (
                  <span {...stylex.props(styles.muted)}>{reportSummary}</span>
                )}
                <Tag tone={errorCount > 0 ? "danger" : "success"} dot>
                  {t("flowForms.s7IssueBadge", { errors: errorCount, warns: warnCount })}
                </Tag>
              </div>
            }
          >
            <div {...stylex.props(styles.summary)}>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7TileErrors")}</span>
                <span {...stylex.props(styles.tileValue, errorCount > 0 ? styles.bad : styles.ok)}>
                  {errorCount}
                </span>
              </div>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7TileWarns")}</span>
                <span {...stylex.props(styles.tileValue, warnCount > 0 ? styles.warn : undefined)}>
                  {warnCount}
                </span>
              </div>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7TileChecks")}</span>
                <span {...stylex.props(styles.tileValue)}>
                  {checks.filter((check) => check.state === "ok").length}/{checks.length}
                </span>
              </div>
            </div>
            <div {...stylex.props(styles.issueWrap)}>
              {report === null && (
                <span {...stylex.props(styles.muted)}>{t("flowForms.s7DerivedNote")}</span>
              )}
              {issues.length === 0 ? (
                <div style={{ alignItems: "center", display: "flex", gap: 8 }}>
                  <Tag tone="success" dot>
                    {t("flowForms.s7AllPass")}
                  </Tag>
                  <span {...stylex.props(styles.muted)}>{t("flowForms.issueEmpty")}</span>
                </div>
              ) : (
                <IssueList issues={issues} />
              )}
            </div>
          </Panel>
          <Panel title={t("flowForms.s7ContentTitle")} hint={t("flowForms.s7ContentHint")}>
            <div {...stylex.props(styles.contentGrid)}>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7ContentTables")}</span>
                <span {...stylex.props(styles.tileValue)}>{detail.tableGroup.tables.length}</span>
              </div>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7ContentBlocks")}</span>
                <span {...stylex.props(styles.tileValue)}>{detail.blocks.length}</span>
              </div>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7ContentBindings")}</span>
                <span {...stylex.props(styles.tileValue)}>
                  {detail.nodeBindings.filter((node) => node.blocks.length > 0).length}
                </span>
              </div>
              <div {...stylex.props(styles.tile)}>
                <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s7ContentDispatch")}</span>
                <span {...stylex.props(styles.tileValue)}>
                  {detail.nodeDispatchers.filter((node) => node.steps.length > 0).length}
                </span>
              </div>
            </div>
            <span {...stylex.props(styles.muted)}>{t("flowForms.s7ContentNote")}</span>
          </Panel>
        </>
      }
      right={
        <>
          <Panel title={t("flowForms.s7Versions")} hint={t("flowForms.s7VersionsHint")}>
            <div {...stylex.props(styles.releaseRow)}>
              <span {...stylex.props(styles.muted)}>{t("flowForms.s7CurrentRelease")}</span>
              <span {...stylex.props(styles.spacer)} />
              <span {...stylex.props(styles.releaseVersion)}>
                {detail.summary.latestReleaseVersion != null
                  ? `v${detail.summary.latestReleaseVersion}`
                  : "—"}
              </span>
            </div>
            {workOrderRule != null && (
              <div {...stylex.props(styles.releaseRow)}>
                <span {...stylex.props(styles.muted)}>{t("flowForms.s7WorkOrderRule")}</span>
                <span {...stylex.props(styles.releaseVersion)}>
                  {workOrderRule.ruleKey} · v{workOrderRule.ruleVersion}
                </span>
              </div>
            )}
            <div {...stylex.props(styles.releaseRow)}>
              <span {...stylex.props(styles.muted)}>{t("flowForms.s7NextRelease")}</span>
              <span {...stylex.props(styles.spacer)} />
              <Tag tone="primary">release v{nextRelease}</Tag>
            </div>
            <div {...stylex.props(styles.releaseRow)}>
              <span {...stylex.props(styles.muted)}>{t("flowForms.s7Manifest")}</span>
              <span {...stylex.props(styles.spacer)} />
              <KeyCap tone="muted">manifestHash</KeyCap>
            </div>
            <div {...stylex.props(styles.publishBox)} style={{ marginTop: 8 }}>
              <span {...stylex.props(styles.publishTitle)}>{t("flowForms.s7PublishTitle")}</span>
              <span {...stylex.props(styles.muted)}>{t("flowForms.s7PublishHint")}</span>
              <Button
                variant="primary"
                disabled={publish.isPending || errorCount > 0}
                onClick={doPublish}
              >
                {t("flowForms.s7Publish")}
              </Button>
              {errorCount > 0 && (
                <span {...stylex.props(styles.bad)}>
                  {t("flowForms.s7PublishBlocked", { count: errorCount })}
                </span>
              )}
            </div>
          </Panel>
          <Panel title={t("flowForms.s7Releases")} hint={`${releaseRows.length}`}>
            {releaseRows.length === 0 ? (
              <Empty text={t("flowForms.s7ReleasesEmpty")} />
            ) : (
              releaseRows.map((row) => (
                <div key={row.releaseVersion} {...stylex.props(styles.releaseRow)}>
                  <span {...stylex.props(styles.releaseVersion)}>v{row.releaseVersion}</span>
                  <span {...stylex.props(styles.releaseMeta)}>
                    form {row.formVersion} · flow {row.processVersion}
                  </span>
                  <span {...stylex.props(styles.spacer)} />
                  <span {...stylex.props(styles.releaseMeta)}>{row.publishedAt.slice(0, 10)}</span>
                </div>
              ))
            )}
          </Panel>
          <div {...stylex.props(styles.footer)}>
            <span {...stylex.props(styles.muted)}>{t("flowForms.s7FooterHint")}</span>
          </div>
        </>
      }
    />
  );
}
