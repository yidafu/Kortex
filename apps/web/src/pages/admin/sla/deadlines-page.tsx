import { Button, Empty } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  errText,
  isNotFound,
  isNotImplemented,
  useDocumentDeadline,
  useTaskDeadlines,
} from "./api";
import type { DocumentDeadline, TaskDeadlineRecord } from "./api-types";

// 工单时限页（/admin/sla/deadlines——S2 时限详情已实现；task-deadlines 随 S6 = 50101 降级）。
// 形态 = 按单号点查（契约 GET /documents/{businessKey}/deadline 无列表端点——列表化挂账联裁）；
// 404 = Empty「无时限记录」非错误横幅；50101 = Empty 降级态（S6 未到批）不判错死循环。
// 挂账注记：任务级时钟记录 50101 降级随 S6 任务面供给批解锁；urge（S3）为单据操作面不在本页。

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", flex: 1, minWidth: 0 },
  crumbbar: { alignItems: "center", display: "flex", gap: 10, padding: "8px 24px 0" },
  crumb: { color: "var(--kx-fg-muted)", fontSize: 12 },
  crumbCurrent: { color: "var(--kx-fg)", fontWeight: 500 },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    gap: 12,
    minHeight: 0,
    padding: "12px 24px 16px",
  },
  inner: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    maxWidth: 1160,
    margin: "0 auto",
    width: "100%",
  },
  filterbar: { alignItems: "flex-end", display: "flex", flexWrap: "wrap", gap: 8 },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  filterInput: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12.5,
    height: 28,
    paddingInline: 8,
    width: 320,
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  sectionTitle: { fontSize: 13, fontWeight: 600, marginBottom: 8 },
  cols: { borderCollapse: "collapse", fontSize: 12.5, width: "100%" },
  colsTh: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    padding: "6px 8px",
    textAlign: "left",
  },
  colsTd: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    padding: "6px 8px",
    verticalAlign: "top",
  },
  keyCol: { color: "var(--kx-fg-muted)", fontSize: 12, width: 160 },
  mono: { fontFamily: "var(--kx-font-mono)" },
  muted: { color: "var(--kx-fg-muted)" },
  error: { color: "var(--kx-danger)", fontSize: 12 },
});

function deadlineRows(deadline: DocumentDeadline): { label: string; value: string }[] {
  const rows: { label: string; value: string }[] = [
    { label: "slaKey", value: deadline.slaKey ?? "—" },
    { label: "status", value: deadline.status },
    { label: "docStatus", value: deadline.docStatus },
    { label: "deadlineAt", value: deadline.deadlineAt ?? "—" },
    { label: "dueAt", value: deadline.dueAt ?? "—" },
    { label: "conclusion", value: deadline.conclusion },
    { label: "deadlineMark", value: deadline.deadlineMark },
    { label: "urgeDeadlineAt", value: deadline.urgeDeadlineAt ?? "—" },
    { label: "overdueAt", value: deadline.overdueAt ?? "—" },
    { label: "escalatedAt", value: deadline.escalatedAt ?? "—" },
    { label: "updateTime", value: deadline.updateTime ?? "—" },
  ];
  return rows;
}

export function SlaDeadlinesPage() {
  const { t } = useTranslation();
  const [businessKeyInput, setBusinessKeyInput] = useState("");
  const [appliedKey, setAppliedKey] = useState<string | null>(null);
  const [guardHint, setGuardHint] = useState("");

  const deadline = useDocumentDeadline(appliedKey);
  const tasks = useTaskDeadlines(appliedKey);

  const deadlineReady = appliedKey !== null && deadline.isSuccess;
  const deadlineNotFound = appliedKey !== null && deadline.isError && isNotFound(deadline.error);
  const deadlineFailed = appliedKey !== null && deadline.isError && !isNotFound(deadline.error);

  const tasksReady = appliedKey !== null && tasks.isSuccess;
  const tasksNotImplemented = appliedKey !== null && tasks.isError && isNotImplemented(tasks.error);
  const tasksNotFound = appliedKey !== null && tasks.isError && isNotFound(tasks.error);
  const tasksFailed =
    appliedKey !== null &&
    tasks.isError &&
    !isNotImplemented(tasks.error) &&
    !isNotFound(tasks.error);

  function applyQuery(): void {
    setGuardHint("");
    if (businessKeyInput.trim() === "") {
      setGuardHint(t("sla.deadlines.businessKeyRequired"));
      return;
    }
    setAppliedKey(businessKeyInput.trim());
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.sla")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("sla.deadlines.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.filterbar)}>
            <div {...stylex.props(styles.fieldCol)}>
              <span {...stylex.props(styles.fieldLabel)}>
                {t("sla.deadlines.businessKeyLabel")}
              </span>
              <input
                {...stylex.props(styles.filterInput)}
                value={businessKeyInput}
                onChange={(e) => setBusinessKeyInput(e.target.value)}
                aria-label={t("sla.deadlines.businessKeyLabel")}
                onKeyDown={(e) => {
                  if (e.key === "Enter") applyQuery();
                }}
              />
            </div>
            <Button size="sm" variant="primary" onClick={applyQuery}>
              {t("sla.common.query")}
            </Button>
            {guardHint !== "" && (
              <span {...stylex.props(styles.error)} role="alert">
                {guardHint}
              </span>
            )}
          </div>

          {appliedKey === null ? (
            <Empty text={t("sla.deadlines.initialEmpty")} />
          ) : (
            <>
              <div {...stylex.props(styles.block)}>
                <div {...stylex.props(styles.sectionTitle)}>
                  {t("sla.deadlines.projectionTitle")}
                </div>
                {deadlineReady ? (
                  <table {...stylex.props(styles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colField")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colValue")}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {deadlineRows(deadline.data).map((row) => (
                        <tr key={row.label}>
                          <td {...stylex.props(styles.colsTd, styles.keyCol, styles.mono)}>
                            {row.label}
                          </td>
                          <td {...stylex.props(styles.colsTd, styles.mono)}>{row.value}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                ) : deadlineNotFound ? (
                  <Empty text={t("sla.deadlines.empty")} />
                ) : deadline.isPending ? (
                  <span {...stylex.props(styles.muted)}>{t("sla.common.loading")}</span>
                ) : (
                  deadlineFailed && (
                    <div {...stylex.props(styles.error)} role="alert">
                      {t("sla.deadlines.queryFailed", { message: errText(deadline.error) })}
                    </div>
                  )
                )}
              </div>
              <div {...stylex.props(styles.block)}>
                <div {...stylex.props(styles.sectionTitle)}>{t("sla.deadlines.taskTitle")}</div>
                {tasksNotImplemented ? (
                  <Empty text={t("sla.deadlines.notImplemented")} />
                ) : tasksReady && tasks.data.length === 0 ? (
                  <Empty text={t("sla.deadlines.taskEmpty")} />
                ) : tasksReady ? (
                  <table {...stylex.props(styles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colTaskId")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colNode")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colStartedAt")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colSignedAt")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colStoppedAt")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colConclusion")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colTto")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.deadlines.colRemind")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("sla.common.statusCol")}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {tasks.data.map((record: TaskDeadlineRecord) => (
                        <tr key={record.taskId}>
                          <td {...stylex.props(styles.colsTd, styles.mono)}>{record.taskId}</td>
                          <td {...stylex.props(styles.colsTd, styles.mono)}>
                            {record.nodeKey ?? "—"}
                          </td>
                          <td {...stylex.props(styles.colsTd, styles.muted)}>{record.startedAt}</td>
                          <td {...stylex.props(styles.colsTd, styles.muted)}>
                            {record.signedAt ?? "—"}
                          </td>
                          <td {...stylex.props(styles.colsTd, styles.muted)}>
                            {record.stoppedAt ?? "—"}
                          </td>
                          <td {...stylex.props(styles.colsTd)}>
                            {record.conclusion === "ON_TIME"
                              ? t("sla.deadlines.conclusionON_TIME")
                              : record.conclusion === "OVERDUE"
                                ? t("sla.deadlines.conclusionOVERDUE")
                                : t("sla.deadlines.conclusionNONE")}
                          </td>
                          <td {...stylex.props(styles.colsTd, styles.mono)}>
                            {record.ttoType} {record.ttoValue}
                          </td>
                          <td {...stylex.props(styles.colsTd)}>{record.remindCount ?? 0}</td>
                          <td {...stylex.props(styles.colsTd)}>
                            {t(
                              record.status === "RUNNING"
                                ? "sla.deadlines.taskStatusRUNNING"
                                : "sla.deadlines.taskStatusSTOPPED",
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                ) : tasks.isPending ? (
                  <span {...stylex.props(styles.muted)}>{t("sla.common.loading")}</span>
                ) : (
                  (tasksNotFound || tasksFailed) && (
                    <Empty
                      text={
                        tasksNotFound
                          ? t("sla.deadlines.empty")
                          : t("sla.deadlines.queryFailed", { message: errText(tasks.error) })
                      }
                    />
                  )
                )}
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
