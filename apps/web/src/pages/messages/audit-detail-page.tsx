import { Button, Empty, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { errText, isNotFound, useMessageAuditDetail } from "./api";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 审计详情页（/messages/audit/$id——三段串联：消息段 → 事件段 → 尝试链升序 + 站内信回执反查；
// 「为什么没收到」六步口径产品化数据源）。

export function AuditDetailPage() {
  const params = useParams({ from: "/messages/audit/$id" });
  const id = Number(params.id);
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const detailQuery = useMessageAuditDetail(id);

  if (detailQuery.isError) {
    return (
      <div {...stylex.props(pageStyles.page)}>
        <CrumbBar segment={t("messages.audit.crumb")} current={t("messages.audit.title")} />
        <div {...stylex.props(pageStyles.panel)}>
          <div {...stylex.props(pageStyles.inner)}>
            <div {...stylex.props(pageStyles.block)}>
              <Empty
                text={
                  isNotFound(detailQuery.error)
                    ? t("messages.auditDetail.notFound")
                    : t("messages.auditDetail.loadFailed") + errText(detailQuery.error)
                }
              />
              <div>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    void navigate({ to: "/messages/audit" });
                  }}
                >
                  {t("messages.auditDetail.backToList")}
                </Button>
              </div>
            </div>
          </div>
        </div>
      </div>
    );
  }

  const detail = detailQuery.data;

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar
        segment={
          <Button
            size="sm"
            variant="ghost"
            onClick={() => void navigate({ to: "/messages/audit" })}
          >
            {t("messages.auditDetail.backToList")}
          </Button>
        }
        current={t("messages.auditDetail.title", { id })}
      />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          {detail === undefined ? (
            <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
          ) : (
            <div {...stylex.props(pageStyles.stack)}>
              {/* 六步口径卡（事件 → 匹配 → 消息 → 尝试 → 回执 逐段核验） */}
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sixStepTitle")}
                </span>
                <span {...stylex.props(pageStyles.hint)}>
                  {t("messages.auditDetail.sixStepHint")}
                </span>
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sectionMessage")}
                </span>
                <table {...stylex.props(pageStyles.cols)}>
                  <tbody>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colTitle")}</th>
                      <td {...stylex.props(pageStyles.colsTd)}>{detail.message.title}</td>
                      <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colStatus")}</th>
                      <td>
                        <Tag
                          tone={
                            detail.message.status === "SENT"
                              ? "success"
                              : detail.message.status === "DEAD"
                                ? "danger"
                                : "muted"
                          }
                          dot
                        >
                          {t(`messages.audit.status${detail.message.status}`)}
                        </Tag>
                      </td>
                    </tr>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.audit.colRecipient")}
                      </th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {detail.message.recipientId} · {detail.message.recipientType}
                      </td>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.common.channelCol")}
                      </th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {detail.message.channelKey}
                      </td>
                    </tr>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>uniqueId</th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {detail.message.uniqueId ?? "—"}
                      </td>
                      <th {...stylex.props(pageStyles.colsTh)}>traceId</th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {detail.message.traceId ?? "—"}
                      </td>
                    </tr>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colRule")}</th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {detail.message.ruleKey} · v{detail.message.ruleVersion}
                      </td>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.audit.colTemplate")}
                      </th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {detail.message.templateKey} · v{detail.message.templateVersion}
                      </td>
                    </tr>
                    <tr>
                      <th {...stylex.props(pageStyles.colsTh)}>
                        {t("messages.audit.colCreateTime")}
                      </th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                        {detail.message.createTime}
                      </td>
                      <th {...stylex.props(pageStyles.colsTh)}>{t("messages.audit.colSentAt")}</th>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                        {detail.message.sentAt ?? "—"}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sectionEvent")}
                </span>
                {detail.event === null || detail.event === undefined ? (
                  <Empty text={t("messages.auditDetail.eventMissing")} />
                ) : (
                  <table {...stylex.props(pageStyles.cols)}>
                    <tbody>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>eventId</th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {detail.event.eventId}
                        </td>
                        <th {...stylex.props(pageStyles.colsTh)}>eventType</th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {detail.event.eventType}
                        </td>
                      </tr>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.eventStatus")}
                        </th>
                        <td>
                          <Tag
                            tone={
                              detail.event.status === "MATCHED"
                                ? "success"
                                : detail.event.status === "FAILED"
                                  ? "danger"
                                  : "muted"
                            }
                            dot
                          >
                            {t(
                              detail.event.status === "MATCHED"
                                ? "messages.auditDetail.eventMatched"
                                : detail.event.status === "FAILED"
                                  ? "messages.auditDetail.eventFailed"
                                  : "messages.auditDetail.eventPendingMatch",
                            )}
                          </Tag>
                        </td>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.matchResult")}
                        </th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {detail.event.matchResult ?? "—"}
                        </td>
                      </tr>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.actorSnapshot")}
                        </th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {detail.event.actorSnapshot ?? "—"}
                        </td>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.formKey")}
                        </th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {detail.event.formKey ?? "—"}
                        </td>
                      </tr>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.matchError")}
                        </th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                          {detail.event.matchError ?? "—"}
                        </td>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.taskId")}
                        </th>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {detail.event.taskId ?? "—"}
                        </td>
                      </tr>
                    </tbody>
                  </table>
                )}
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sectionAttempts")}
                </span>
                {detail.attempts.length === 0 ? (
                  <Empty text={t("messages.auditDetail.attemptsEmpty")} />
                ) : (
                  <table {...stylex.props(pageStyles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.auditDetail.attemptCol")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.audit.colStatus")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>errorCode</th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.channelDetail.healthColDetail")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.audit.colSentAt")}
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      {detail.attempts.map((attempt) => (
                        <tr key={attempt.attemptNo}>
                          <td {...stylex.props(pageStyles.colsTd)}>
                            {t("messages.auditDetail.attemptNo", { n: attempt.attemptNo })}
                          </td>
                          <td>
                            <Tag tone={attempt.result === "SUCCESS" ? "success" : "danger"} dot>
                              {t(
                                attempt.result === "SUCCESS"
                                  ? "messages.auditDetail.attemptSuccess"
                                  : "messages.auditDetail.attemptFail",
                              )}
                            </Tag>
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                            {attempt.errorCode ?? "—"}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                            {attempt.errorMessage ?? "—"}
                          </td>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                            {attempt.sentAt}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sectionReceipt")}
                </span>
                <span {...stylex.props(pageStyles.hint)}>
                  {detail.readStatus === null || detail.readStatus === undefined
                    ? t("messages.auditDetail.receiptNone")
                    : detail.readStatus === "READ"
                      ? t("messages.auditDetail.receiptRead", { readAt: detail.readAt ?? "—" })
                      : t("messages.auditDetail.receiptUnread")}
                </span>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
