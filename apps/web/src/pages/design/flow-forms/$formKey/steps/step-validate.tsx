// 步⑦ 校验与发布（R15 §11.3⑦ 一期档——validate/publish 后端 R15-4 前为 501 占位：
// 按钮禁用态 + 「随 R15-4 批解锁」注记；issue 分组呈现组件先落（readiness 派生过渡呈现，
// 数据面就绪后零改动接真）；版本历史 GET releases 501 → 空态注记。
import { Button, Empty, KeyCap, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { isNotImplementedError, useFlowFormReleases, type FlowFormDetail } from "../../api";
import { issuesFromReadiness, readinessMap } from "../../session";
import { IssueList } from "../components/issue-list";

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
  columns: { alignItems: "start", display: "flex", gap: 12, minWidth: 0 },
  left: { display: "flex", flex: "1 1 0%", flexDirection: "column", gap: 12, minWidth: 0 },
  right: { flex: "0 0 380px", minWidth: 0 },
  toolRow: { alignItems: "center", display: "flex", gap: 8 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  table: { width: "100%", borderCollapse: "collapse", fontSize: 12.5 },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontWeight: 400,
    padding: "6px 10px",
    textAlign: "left",
  },
  td: { borderBottom: "1px solid var(--kx-border)", color: "var(--kx-fg)", padding: "6px 10px" },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  sectionTitle: { color: "var(--kx-fg-muted)", fontSize: 12, fontWeight: 600, marginBottom: 6 },
});

export function StepValidate({ formKey, detail }: { formKey: string; detail: FlowFormDetail }) {
  const { t } = useTranslation();
  const releases = useFlowFormReleases(formKey);
  const readiness = readinessMap(detail.readiness);
  const step7 = readiness["7"];
  const derivedIssues = issuesFromReadiness(detail.readiness);
  const releases501 = releases.error !== null && isNotImplementedError(releases.error);
  const releaseRows = releases.data?.items ?? [];

  return (
    <div>
      {!step7.ready && (
        <div {...stylex.props(styles.banner)}>
          {t("flowForms.stepNotReady", { reason: step7.reason })}
        </div>
      )}
      <div {...stylex.props(styles.columns)}>
        <div {...stylex.props(styles.left)}>
          <Panel
            title={t("flowForms.s7ReportTitle")}
            actions={
              <div {...stylex.props(styles.toolRow)}>
                <Tag tone="muted">{t("flowForms.s7LockedNote")}</Tag>
                <Button size="sm" disabled>
                  {t("flowForms.s7RunValidate")}
                </Button>
                <Button size="sm" variant="primary" disabled>
                  {t("flowForms.s7Publish")}
                </Button>
              </div>
            }
          >
            <span {...stylex.props(styles.muted)}>{t("flowForms.s7NoReport")}</span>
          </Panel>
          <Panel title={t("flowForms.s7ReadinessTitle")} hint="GET /flow-forms/{formKey} readiness">
            <IssueList issues={derivedIssues} />
            {derivedIssues.length === 0 && (
              <span {...stylex.props(styles.muted)}>{t("flowForms.issueEmpty")}</span>
            )}
          </Panel>
        </div>
        <div {...stylex.props(styles.right)}>
          <Panel title={t("flowForms.s7Releases")}>
            {releases501 ? (
              <Empty text={t("flowForms.s7ReleasesEmpty")} />
            ) : releaseRows.length === 0 ? (
              <Empty text={t("flowForms.s7ReleasesEmpty")} />
            ) : (
              <table {...stylex.props(styles.table)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colReleaseVersion")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colFormVersion")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colProcVersion")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colPublishedAt")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colPublishedBy")}</th>
                  </tr>
                </thead>
                <tbody>
                  {releaseRows.map((row) => (
                    <tr key={row.releaseVersion}>
                      <td {...stylex.props(styles.td, styles.mono)}>v{row.releaseVersion}</td>
                      <td {...stylex.props(styles.td, styles.mono)}>{row.formVersion}</td>
                      <td {...stylex.props(styles.td, styles.mono)}>{row.processVersion}</td>
                      <td {...stylex.props(styles.td, styles.mono)}>
                        {row.publishedAt.slice(0, 16).replace("T", " ")}
                      </td>
                      <td {...stylex.props(styles.td)}>{row.publishedBy}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </Panel>
          <div style={{ marginTop: 8 }} {...stylex.props(styles.toolRow)}>
            <KeyCap tone="muted">{`manifestHash → ReleaseDetail（#13）`}</KeyCap>
          </div>
        </div>
      </div>
    </div>
  );
}
