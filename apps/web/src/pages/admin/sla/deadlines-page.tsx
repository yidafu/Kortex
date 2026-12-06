import { Button, Empty, Input, PageHeader, Table, TBody, Td, Th, THead, Tr } from "@kortex/ui";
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
  tdTop: { verticalAlign: "top" },
  keyCol: { color: "var(--kx-fg-muted)", fontSize: 12, width: 160 },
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
      <PageHeader
        title={t("nav.item.admin.sla.deadlines")}
        desc={t("sla.deadlines.businessKeyLabel")}
      />
      <div style={{ paddingTop: 12 }}>
        <div>
          <div {...stylex.props(styles.filterbar)}>
            <div {...stylex.props(styles.fieldCol)}>
              <span {...stylex.props(styles.fieldLabel)}>
                {t("sla.deadlines.businessKeyLabel")}
              </span>
              <Input
                value={businessKeyInput}
                onChange={setBusinessKeyInput}
                ariaLabel={t("sla.deadlines.businessKeyLabel")}
                mono
                size="sm"
                width={320}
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
                  <Table>
                    <THead>
                      <Tr>
                        <Th>{t("sla.deadlines.colField")}</Th>
                        <Th>{t("sla.deadlines.colValue")}</Th>
                      </Tr>
                    </THead>
                    <TBody>
                      {deadlineRows(deadline.data).map((row) => (
                        <Tr key={row.label}>
                          <Td mono className={stylex.props(styles.tdTop, styles.keyCol).className}>
                            {row.label}
                          </Td>
                          <Td mono className={stylex.props(styles.tdTop).className}>
                            {row.value}
                          </Td>
                        </Tr>
                      ))}
                    </TBody>
                  </Table>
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
                  <Table>
                    <THead>
                      <Tr>
                        <Th>{t("sla.deadlines.colTaskId")}</Th>
                        <Th>{t("sla.deadlines.colNode")}</Th>
                        <Th>{t("sla.deadlines.colStartedAt")}</Th>
                        <Th>{t("sla.deadlines.colSignedAt")}</Th>
                        <Th>{t("sla.deadlines.colStoppedAt")}</Th>
                        <Th>{t("sla.deadlines.colConclusion")}</Th>
                        <Th>{t("sla.deadlines.colTto")}</Th>
                        <Th>{t("sla.deadlines.colRemind")}</Th>
                        <Th>{t("sla.common.statusCol")}</Th>
                      </Tr>
                    </THead>
                    <TBody>
                      {tasks.data.map((record: TaskDeadlineRecord) => (
                        <Tr key={record.taskId}>
                          <Td mono className={stylex.props(styles.tdTop).className}>
                            {record.taskId}
                          </Td>
                          <Td mono className={stylex.props(styles.tdTop).className}>
                            {record.nodeKey ?? "—"}
                          </Td>
                          <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                            {record.startedAt}
                          </Td>
                          <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                            {record.signedAt ?? "—"}
                          </Td>
                          <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                            {record.stoppedAt ?? "—"}
                          </Td>
                          <Td className={stylex.props(styles.tdTop).className}>
                            {record.conclusion === "ON_TIME"
                              ? t("sla.deadlines.conclusionON_TIME")
                              : record.conclusion === "OVERDUE"
                                ? t("sla.deadlines.conclusionOVERDUE")
                                : t("sla.deadlines.conclusionNONE")}
                          </Td>
                          <Td mono className={stylex.props(styles.tdTop).className}>
                            {record.ttoType} {record.ttoValue}
                          </Td>
                          <Td className={stylex.props(styles.tdTop).className}>
                            {record.remindCount ?? 0}
                          </Td>
                          <Td className={stylex.props(styles.tdTop).className}>
                            {t(
                              record.status === "RUNNING"
                                ? "sla.deadlines.taskStatusRUNNING"
                                : "sla.deadlines.taskStatusSTOPPED",
                            )}
                          </Td>
                        </Tr>
                      ))}
                    </TBody>
                  </Table>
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
