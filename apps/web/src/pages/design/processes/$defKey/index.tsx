// 流程定义详情 / 只读设计器（/design/processes/$defKey——路由布局方案 §4.2 一期只读档：
// 只读画布（BpmnViewer lazy mount——bpmn-js 不进首包）+ 版本与发布信息卡 + 发布校验。
// 校验 = 契约 POST /process-definitions/{defKey}/validate（bpmnXml 必填——对最新已发布版本执行；
// 无已发布版本给占位说明）。编辑能力随流程定义编辑批（导入/画布编辑二期登记）。
import { ApiError } from "@kortex/api-client";
import { Button, DetailGrid, Empty, KeyCap, PageHeader, Panel, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { Suspense, lazy, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { fmtDateTime } from "../../../../lib/fmt";
import { ensureDesignStrings } from "../../strings";
import {
  useProcessDefinition,
  useProcessVersionDetail,
  useProcessVersions,
  validateProcessDefinition,
  type ValidationReport,
} from "../api";

// 只读查看器惰性 chunk（bpmn-js 数百 KB 不进首包——React.lazy 边界 + rolldown 自动分包）
const BpmnViewer = lazy(() => import("@kortex/bpmn").then((m) => ({ default: m.BpmnViewer })));

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  canvasBody: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    minHeight: 480,
    minWidth: 0,
    overflow: "hidden",
    position: "relative",
  },
  canvasFill: { display: "flex", flex: "1 1 0%", minHeight: 420, minWidth: 0 },
  versionRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12.5,
    gap: 10,
    padding: "6px 2px",
  },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
  kv: { display: "flex", flexDirection: "column", gap: 8, fontSize: 12.5 },
  issueRow: {
    alignItems: "flex-start",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    padding: "6px 2px",
  },
  actions: { alignItems: "center", display: "flex", gap: 8, marginTop: 8 },
});

export function ProcessDesignerPage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  // 路由 C1 接线在途（PENDING_ROUTES 白名单）——strict:false 参数读取（跨路由 mount 安全形）
  const params = useParams({ strict: false }) as { defKey?: string };
  const defKey = params.defKey ?? "";

  const detail = useProcessDefinition(defKey !== "" ? defKey : null);
  const versions = useProcessVersions(defKey !== "" ? defKey : null);
  // 只读画布载荷 = 最新已发布版本 BPMN XML（latestVersion = 0 从未发布 → 空态说明）
  const latestVersion = useMemo(() => {
    const list = versions.data?.items ?? [];
    if (list.length === 0) return null;
    return Math.max(...list.map((entry) => entry.version));
  }, [versions.data]);
  const versionDetail = useProcessVersionDetail(defKey !== "" ? defKey : null, latestVersion);

  // 校验结果（契约有 validate——按钮触发，issues 分级渲染）
  const [report, setReport] = useState<ValidationReport | null>(null);
  const [validating, setValidating] = useState(false);
  const runValidate = (): void => {
    const xml = versionDetail.data?.bpmnXml;
    if (defKey === "" || xml === undefined || xml === null) return;
    setValidating(true);
    validateProcessDefinition(defKey, xml)
      .then(setReport)
      .catch((err: unknown) => {
        toast(
          t("design.processes.validateFailed", {
            message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
          }),
          "danger",
        );
      })
      .finally(() => setValidating(false));
  };

  const def = detail.data;

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={def?.name ?? t("design.processes.designerTitle")}
        badge={defKey}
        status={
          def?.status !== undefined && def?.status !== null
            ? {
                label:
                  def.status === "PUBLISHED"
                    ? t("design.processes.statusPublished")
                    : def.status === "SUSPENDED"
                      ? t("design.processes.statusSuspended")
                      : t("design.processes.statusEditing"),
                tone:
                  def.status === "PUBLISHED"
                    ? "primary"
                    : def.status === "SUSPENDED"
                      ? "warning"
                      : "muted",
              }
            : undefined
        }
        desc={
          latestVersion !== null
            ? t("design.processes.descLatest", {
                version: latestVersion,
                time: fmtDateTime(
                  versions.data?.items.find((entry) => entry.version === latestVersion)
                    ?.publishedAt ?? null,
                ),
              })
            : t("design.processes.descNever")
        }
        backLabel={t("design.processes.backToList")}
        onBack={() => {
          void navigate({ href: "/design/processes" });
        }}
      />
      {detail.isError ? (
        <Empty text={t("design.processes.loadFailed", { message: "404" })} />
      ) : (
        <DetailGrid
          rail={
            <>
              <Panel title={t("design.processes.infoTitle")}>
                <div {...stylex.props(styles.kv)}>
                  <div>
                    <span {...stylex.props(styles.muted)}>
                      {t("design.processes.infoDraftVersion")}:{" "}
                    </span>
                    {def?.draftVersionNo ?? 0}
                  </div>
                  <div>
                    <span {...stylex.props(styles.muted)}>
                      {t("design.processes.infoPublishedAt")}:{" "}
                    </span>
                    {fmtDateTime(def?.publishedAt ?? null)}
                  </div>
                  <div>
                    <span {...stylex.props(styles.muted)}>
                      {t("design.processes.infoLatestHash")}:{" "}
                    </span>
                    {def?.latestIrHash !== null && def?.latestIrHash !== undefined ? (
                      <span {...stylex.props(styles.mono)}>{def.latestIrHash.slice(0, 16)}…</span>
                    ) : (
                      "—"
                    )}
                  </div>
                </div>
              </Panel>
              <Panel title={t("design.processes.versionsTitle")}>
                {(versions.data?.items ?? []).length === 0 ? (
                  <Empty text={t("design.processes.versionsEmpty")} />
                ) : (
                  (versions.data?.items ?? []).map((entry) => (
                    <div key={entry.version} {...stylex.props(styles.versionRow)}>
                      <KeyCap>v{entry.version}</KeyCap>
                      <span {...stylex.props(styles.mono)}>{entry.irHash.slice(0, 12)}…</span>
                      <span {...stylex.props(styles.spacer)} />
                      <span {...stylex.props(styles.muted)}>
                        {fmtDateTime(entry.publishedAt ?? null)}
                      </span>
                    </div>
                  ))
                )}
              </Panel>
              <Panel title={t("design.processes.validateTitle")}>
                {latestVersion === null ? (
                  <div {...stylex.props(styles.muted)}>{t("design.processes.validateEmpty")}</div>
                ) : (
                  <>
                    {report !== null && (
                      <div style={{ marginBottom: 8 }}>
                        <Tag tone={report.valid ? "success" : "danger"} dot>
                          {report.valid
                            ? t("design.processes.validateValid")
                            : `${t("design.processes.issueError")} ${report.issues.filter((i) => i.level === "ERROR").length}`}
                        </Tag>
                      </div>
                    )}
                    {report?.issues.map((issue, index) => (
                      <div key={index} {...stylex.props(styles.issueRow)}>
                        <Tag tone={issue.level === "ERROR" ? "danger" : "warning"}>
                          {issue.level === "ERROR"
                            ? t("design.processes.issueError")
                            : t("design.processes.issueWarn")}
                        </Tag>
                        <span>
                          {issue.checkId}{" "}
                          {issue.fieldKey !== null && issue.fieldKey !== undefined
                            ? `· ${issue.fieldKey}`
                            : ""}{" "}
                          — {issue.message}
                        </span>
                      </div>
                    ))}
                    <div {...stylex.props(styles.actions)}>
                      <Button size="sm" disabled={validating} onClick={runValidate}>
                        {t("design.processes.validateRun")}
                      </Button>
                    </div>
                  </>
                )}
              </Panel>
            </>
          }
        >
          <Panel title={t("design.processes.canvasTitle")} hint={defKey}>
            <div {...stylex.props(styles.canvasBody)}>
              {latestVersion === null ? (
                <div
                  style={{
                    display: "flex",
                    flex: 1,
                    alignItems: "center",
                    justifyContent: "center",
                  }}
                >
                  <Empty text={t("design.processes.canvasNoVersion")} />
                </div>
              ) : versionDetail.isLoading ? (
                <div
                  style={{
                    display: "flex",
                    flex: 1,
                    alignItems: "center",
                    justifyContent: "center",
                  }}
                >
                  <Empty text={t("design.processes.canvasLoading")} />
                </div>
              ) : (
                <div {...stylex.props(styles.canvasFill)}>
                  <Suspense fallback={<Empty text={t("design.processes.canvasLoading")} />}>
                    <BpmnViewer
                      key={`${defKey}:${latestVersion}`}
                      xml={versionDetail.data?.bpmnXml ?? undefined}
                    />
                  </Suspense>
                </div>
              )}
            </div>
          </Panel>
        </DetailGrid>
      )}
    </div>
  );
}
