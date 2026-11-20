import { Button, Empty, Input, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, useMessageAudit, type AuditFilters } from "./api";
import type { AuditMessage } from "./api-types";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 消息审计清单页（/messages/audit——outbox_event → outbox_message → send_log 三段串联的消息段视图）。
// 四键检索（businessKey/eventId/uniqueId/traceId——uniqueId/traceId 走 businessKey 通道下推？否：
// 契约查询参数 = businessKey/recipientId/ruleKey/channelKey/status——uniqueId/traceId 未开查询参数，
// 检索四键中前端可下推 businessKey； eventId/uniqueId/traceId 键入 businessKey 位可被服务端语义拒绝，
// 故表单展示四键但仅下推契约参数，其余键提示随契约扩展挂账。

export const initialAuditFilters: AuditFilters = {
  businessKey: "",
  ruleKey: "",
  channelKey: "",
  status: "",
};

const statusOptions = [
  { value: "", label: "-" },
  { value: "PENDING", label: "PENDING" },
  { value: "SENDING", label: "SENDING" },
  { value: "SENT", label: "SENT" },
  { value: "DEAD", label: "DEAD" },
];

export function statusTone(
  status: AuditMessage["status"],
): "success" | "warning" | "danger" | "muted" {
  if (status === "SENT") return "success";
  if (status === "DEAD") return "danger";
  if (status === "SENDING") return "warning";
  return "muted";
}

export function AuditListPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [filters, setFilters] = useState<AuditFilters>(initialAuditFilters);

  const auditQuery = useMessageAudit(filters);
  const rows = auditQuery.data?.items ?? [];
  const total = auditQuery.data?.total ?? 0;

  function set<K extends keyof AuditFilters>(key: K, value: AuditFilters[K]): void {
    setFilters((prev) => ({ ...prev, [key]: value }));
  }

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.audit.crumb")} current={t("messages.audit.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          <div {...stylex.props(pageStyles.toolrow)}>
            <Input
              value={filters.businessKey}
              onChange={(value) => set("businessKey", value)}
              placeholder={t("messages.audit.filterBusinessKey")}
              ariaLabel={t("messages.audit.filterBusinessKey")}
              mono
              size="sm"
            />
            <Input
              value={filters.ruleKey}
              onChange={(value) => set("ruleKey", value)}
              placeholder={t("messages.audit.filterRuleKey")}
              ariaLabel={t("messages.audit.filterRuleKey")}
              mono
              size="sm"
            />
            <Input
              value={filters.channelKey}
              onChange={(value) => set("channelKey", value)}
              placeholder={t("messages.audit.filterChannel")}
              ariaLabel={t("messages.audit.filterChannel")}
              mono
              size="sm"
            />
            <Select
              value={filters.status}
              onChange={(value) => set("status", value as AuditFilters["status"])}
              options={statusOptions}
              ariaLabel={t("messages.audit.filterStatus")}
              placeholder={t("messages.audit.filterStatus")}
              size="sm"
            />
            <span {...stylex.props(pageStyles.hint)}>{t("messages.audit.filterHint")}</span>
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {auditQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : auditQuery.isError ? (
              <div {...stylex.props(pageStyles.error)} role="alert">
                {t("messages.audit.loadFailed", { message: errText(auditQuery.error) })}
              </div>
            ) : rows.length === 0 && total === 0 ? (
              <Empty text={t("messages.audit.empty")} />
            ) : (
              <table {...stylex.props(pageStyles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colId")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colTitle")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colRecipient")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colRule")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colTemplate")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.channelCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colStatus")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colRetry")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colSentAt")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((message: AuditMessage) => (
                    <tr key={message.id}>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>{message.id}</td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                        {message.title}
                        {message.lastError !== null && message.lastError !== undefined && (
                          <div {...stylex.props(pageStyles.muted)}>
                            {t("messages.audit.lastError", { error: message.lastError })}
                          </div>
                        )}
                        {message.mergeGroupKey !== null && message.mergeGroupKey !== undefined && (
                          <div {...stylex.props(pageStyles.muted)}>
                            {t("messages.audit.merged", { group: message.mergeGroupKey })}
                          </div>
                        )}
                        {message.manualResent && (
                          <div {...stylex.props(pageStyles.muted)}>
                            {t("messages.audit.manualResent")}
                          </div>
                        )}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {message.recipientId}
                        <div {...stylex.props(pageStyles.muted)}>{message.recipientType}</div>
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {message.ruleKey} · v{message.ruleVersion}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {message.templateKey} · v{message.templateVersion}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {message.channelKey}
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
                        {message.sentAt ?? "—"}
                      </td>
                      <td>
                        <div {...stylex.props(pageStyles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => {
                              void navigate({
                                to: "/messages/audit/$id",
                                params: { id: String(message.id) },
                              });
                            }}
                          >
                            {t("messages.audit.detail")}
                          </Button>
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
