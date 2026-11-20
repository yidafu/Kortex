import { Button, Dialog, Empty, Select, Tag, Tabs, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  errText,
  exportDeadLettersCsv,
  useDeadLetterMutations,
  useDeadLetters,
  useMessageAudit,
  useMessageStats,
} from "./api";
import type { DeadLetter } from "./api-types";
import { CrumbBar } from "./crumb";
import { statusTone } from "./audit-page";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 发送与死信页（/messages/outbox——设计文档 §4.1 发送记录页：状态机视图 + 死信页签）。
// 状态机视图 = 投递状态分布条（stats summary 直读）+ 审计消息段列表（status 筛选复用）；
// 死信 = 列表 + 重发（DEAD∧UNHANDLED 前置 40973）/ 丢弃 / CSV 导出（text/csv 直下载旁路信封）。

type DeadHandleStatus = "" | "UNHANDLED" | "RESENT" | "DISCARDED";

const deadFilterOptions = [
  { value: "", label: "-" },
  { value: "UNHANDLED", label: "UNHANDLED" },
  { value: "RESENT", label: "RESENT" },
  { value: "DISCARDED", label: "DISCARDED" },
];

export function OutboxPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const statsQuery = useMessageStats();
  const [tab, setTab] = useState("messages");
  const [statusFilter, setStatusFilter] = useState<"" | "PENDING" | "SENDING" | "SENT" | "DEAD">(
    "",
  );
  const [deadFilter, setDeadFilter] = useState<DeadHandleStatus>("");
  const [opError, setOpError] = useState("");
  const [confirmAction, setConfirmAction] = useState<{
    kind: "resend" | "discard";
    row: DeadLetter;
  } | null>(null);

  const auditQuery = useMessageAudit({
    businessKey: "",
    ruleKey: "",
    channelKey: "",
    status: statusFilter,
  });
  const deadQuery = useDeadLetters(deadFilter);
  const { resend, discard } = useDeadLetterMutations();

  const stats = statsQuery.data;

  async function exportCsv(): Promise<void> {
    setOpError("");
    try {
      const blob = await exportDeadLettersCsv(deadFilter);
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = "dead-letters.csv";
      anchor.click();
      URL.revokeObjectURL(url);
    } catch (e) {
      setOpError(t("messages.outbox.exportFailed", { message: errText(e) }));
    }
  }

  async function confirmRun(): Promise<void> {
    if (confirmAction === null) return;
    setOpError("");
    try {
      if (confirmAction.kind === "resend") {
        const messageId = await resend.mutateAsync(confirmAction.row.id);
        toast(t("messages.outbox.resendOk", { messageId }));
      } else {
        await discard.mutateAsync(confirmAction.row.id);
        toast(t("messages.outbox.discardOk"));
      }
      setConfirmAction(null);
    } catch (e) {
      setOpError(errText(e));
      setConfirmAction(null);
    }
  }

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.outbox.crumb")} current={t("messages.outbox.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          <Tabs
            ariaLabel={t("messages.outbox.title")}
            activeKey={tab}
            onChange={setTab}
            tabs={[
              { key: "messages", label: t("messages.outbox.tabMessages") },
              { key: "dead", label: t("messages.outbox.tabDeadLetters") },
            ]}
          />
          {tab === "messages" && (
            <div {...stylex.props(pageStyles.tabPanel)}>
              <div {...stylex.props(pageStyles.kpiRow)}>
                <Tag tone="muted" dot>
                  {`PENDING ${stats?.pending ?? "—"}`}
                </Tag>
                <Tag tone="warning" dot>
                  {`SENDING ${stats?.sending ?? "—"}`}
                </Tag>
                <Tag tone="success" dot>
                  {`SENT ${stats?.sentLast24h ?? "—"}`}
                </Tag>
                <Tag tone="danger" dot>
                  {`DEAD ${stats?.dead ?? "—"}`}
                </Tag>
                <span {...stylex.props(pageStyles.hint)}>
                  {t("messages.outbox.distributionHint")}
                </span>
              </div>
              <div {...stylex.props(pageStyles.toolrow)}>
                <Select
                  value={statusFilter}
                  onChange={(value) => setStatusFilter(value as typeof statusFilter)}
                  options={[
                    { value: "", label: "-" },
                    { value: "PENDING", label: "PENDING" },
                    { value: "SENDING", label: "SENDING" },
                    { value: "SENT", label: "SENT" },
                    { value: "DEAD", label: "DEAD" },
                  ]}
                  ariaLabel={t("messages.audit.filterStatus")}
                  placeholder={t("messages.audit.filterStatus")}
                  size="sm"
                />
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => void navigate({ to: "/messages/audit" })}
                >
                  {t("messages.outbox.goAudit")}
                </Button>
              </div>
              <div {...stylex.props(pageStyles.block)}>
                {auditQuery.isPending ? (
                  <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
                ) : (auditQuery.data?.items ?? []).length === 0 ? (
                  <Empty text={t("messages.outbox.messagesEmpty")} />
                ) : (
                  <table {...stylex.props(pageStyles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colId")}</th>
                        <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colTitle")}</th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.audit.colRecipient")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.audit.colStatus")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colRetry")}</th>
                        <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colNext")}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {(auditQuery.data?.items ?? []).slice(0, 20).map((message) => (
                        <tr key={message.id}>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                            {message.id}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                            {message.title}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                            {message.recipientId}
                          </td>
                          <td>
                            <Tag tone={statusTone(message.status)} dot>
                              {t(`messages.audit.status${message.status}`)}
                            </Tag>
                          </td>
                          <td {...stylex.props(pageStyles.colsTd)}>
                            {message.retryCount}/{message.maxRetry}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                            {message.nextAttemptAt ?? "—"}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </div>
            </div>
          )}
          {tab === "dead" && (
            <div {...stylex.props(pageStyles.tabPanel)}>
              <div {...stylex.props(pageStyles.toolrow)}>
                <Select
                  value={deadFilter}
                  onChange={(value) => setDeadFilter(value as DeadHandleStatus)}
                  options={deadFilterOptions}
                  ariaLabel={t("messages.outbox.deadFilter")}
                  placeholder={t("messages.outbox.deadFilter")}
                  size="sm"
                />
                <Button size="sm" variant="secondary" onClick={() => void exportCsv()}>
                  {t("messages.outbox.exportCsv")}
                </Button>
                <span {...stylex.props(pageStyles.hint)}>{t("messages.outbox.exportNote")}</span>
              </div>
              <div {...stylex.props(pageStyles.block)}>
                {deadQuery.isPending ? (
                  <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
                ) : (deadQuery.data?.items ?? []).length === 0 ? (
                  <Empty text={t("messages.outbox.deadEmpty")} />
                ) : (
                  <table {...stylex.props(pageStyles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColId")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColTitle")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColRecipient")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColRule")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColChannel")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColReason")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColRetry")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColDeadAt")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.outbox.deadColHandle")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.opCol")}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {(deadQuery.data?.items ?? []).map((row: DeadLetter) => (
                        <tr key={row.id}>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>{row.id}</td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                            {row.title}
                            <div {...stylex.props(pageStyles.muted, pageStyles.mono)}>
                              {t("messages.outbox.deadColMessage")} {row.messageId} · {row.uniqueId}
                            </div>
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                            {row.recipientId}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                            {row.ruleKey}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                            {row.channelKey}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd)}>
                            <div {...stylex.props(pageStyles.smallMono)}>{row.failReason}</div>
                          </td>
                          <td {...stylex.props(pageStyles.colsTd)}>{row.retryCount}</td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                            {row.deadAt}
                          </td>
                          <td>
                            <Tag
                              tone={
                                row.handleStatus === "UNHANDLED"
                                  ? "danger"
                                  : row.handleStatus === "RESENT"
                                    ? "success"
                                    : "muted"
                              }
                              dot
                            >
                              {t(`messages.outbox.handle${row.handleStatus}`)}
                            </Tag>
                            {row.handledBy !== null && row.handledBy !== undefined && (
                              <div {...stylex.props(pageStyles.muted)}>
                                {t("messages.outbox.handledBy", {
                                  by: row.handledBy,
                                  time: row.handleTime ?? "—",
                                })}
                              </div>
                            )}
                          </td>
                          <td>
                            <div {...stylex.props(pageStyles.opsRow)}>
                              {row.handleStatus === "UNHANDLED" && (
                                <>
                                  <Button
                                    size="sm"
                                    variant="secondary"
                                    onClick={() => setConfirmAction({ kind: "resend", row })}
                                  >
                                    {t("messages.outbox.resend")}
                                  </Button>
                                  <Button
                                    size="sm"
                                    variant="secondary"
                                    onClick={() => setConfirmAction({ kind: "discard", row })}
                                  >
                                    {t("messages.outbox.discard")}
                                  </Button>
                                </>
                              )}
                              {row.handleStatus !== "UNHANDLED" && (
                                <span {...stylex.props(pageStyles.muted)}>
                                  {t("messages.common.none")}
                                </span>
                              )}
                            </div>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </div>
            </div>
          )}
          {opError !== "" && (
            <div {...stylex.props(pageStyles.error)} role="alert">
              {opError}
            </div>
          )}
        </div>
      </div>
      {confirmAction !== null && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open) setConfirmAction(null);
          }}
          title={t(
            confirmAction.kind === "resend" ? "messages.outbox.resend" : "messages.outbox.discard",
          )}
          width={460}
          footer={
            <div {...stylex.props(pageStyles.footer)}>
              <Button variant="secondary" onClick={() => setConfirmAction(null)}>
                {t("messages.common.cancel")}
              </Button>
              <Button
                variant="primary"
                disabled={resend.isPending || discard.isPending}
                onClick={() => void confirmRun()}
              >
                {t("messages.common.confirm")}
              </Button>
            </div>
          }
        >
          <div {...stylex.props(pageStyles.empty)}>
            {t(
              confirmAction.kind === "resend"
                ? "messages.outbox.resendConfirm"
                : "messages.outbox.discardConfirm",
              { id: confirmAction.row.id },
            )}
          </div>
        </Dialog>
      )}
    </div>
  );
}
