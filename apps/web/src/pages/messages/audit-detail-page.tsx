import { Button, Empty, PageHeader, Table, TBody, Td, Th, THead, Tr, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { errText, isNotFound, useMessageAuditDetail } from "./api";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 审计详情页（/admin/messages/audit/$id——三段串联：消息段 → 事件段 → 尝试链升序 + 站内信回执反查；
// 「为什么没收到」六步口径产品化数据源）。

export function AuditDetailPage() {
  const params = useParams({ from: "/admin/messages/audit/$id" });
  const id = Number(params.id);
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const detailQuery = useMessageAuditDetail(id);

  if (detailQuery.isError) {
    return (
      <div {...stylex.props(pageStyles.page)}>
        <PageHeader
          title={t("page.messages.auditDetail")}
          badge={`#${params.id}`}
          backLabel={t("messages.auditDetail.backToList")}
          onBack={() => void navigate({ to: "/admin/messages/audit" })}
        />
        <div {...stylex.props(pageStyles.content)}>
          <div>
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
      <PageHeader
        title={t("page.messages.auditDetail")}
        badge={`#${id}`}
        backLabel={t("messages.auditDetail.backToList")}
        onBack={() => void navigate({ to: "/admin/messages/audit" })}
      />
      <div {...stylex.props(pageStyles.content)}>
        <div>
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
                <Table>
                  <TBody>
                    <Tr>
                      <Th scope="row">{t("messages.audit.colTitle")}</Th>
                      <Td>{detail.message.title}</Td>
                      <Th scope="row">{t("messages.audit.colStatus")}</Th>
                      <Td>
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
                      </Td>
                    </Tr>
                    <Tr>
                      <Th scope="row">{t("messages.audit.colRecipient")}</Th>
                      <Td mono>
                        {detail.message.recipientId} · {detail.message.recipientType}
                      </Td>
                      <Th scope="row">{t("messages.common.channelCol")}</Th>
                      <Td mono>{detail.message.channelKey}</Td>
                    </Tr>
                    <Tr>
                      <Th scope="row">uniqueId</Th>
                      <Td mono>{detail.message.uniqueId ?? "—"}</Td>
                      <Th scope="row">traceId</Th>
                      <Td mono>{detail.message.traceId ?? "—"}</Td>
                    </Tr>
                    <Tr>
                      <Th scope="row">{t("messages.audit.colRule")}</Th>
                      <Td mono>
                        {detail.message.ruleKey} · v{detail.message.ruleVersion}
                      </Td>
                      <Th scope="row">{t("messages.audit.colTemplate")}</Th>
                      <Td mono>
                        {detail.message.templateKey} · v{detail.message.templateVersion}
                      </Td>
                    </Tr>
                    <Tr>
                      <Th scope="row">{t("messages.audit.colCreateTime")}</Th>
                      <Td style={{ color: "var(--kx-fg-muted)" }}>{detail.message.createTime}</Td>
                      <Th scope="row">{t("messages.audit.colSentAt")}</Th>
                      <Td style={{ color: "var(--kx-fg-muted)" }}>
                        {detail.message.sentAt ?? "—"}
                      </Td>
                    </Tr>
                  </TBody>
                </Table>
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sectionEvent")}
                </span>
                {detail.event === null || detail.event === undefined ? (
                  <Empty text={t("messages.auditDetail.eventMissing")} />
                ) : (
                  <Table>
                    <TBody>
                      <Tr>
                        <Th scope="row">eventId</Th>
                        <Td mono>{detail.event.eventId}</Td>
                        <Th scope="row">eventType</Th>
                        <Td mono>{detail.event.eventType}</Td>
                      </Tr>
                      <Tr>
                        <Th scope="row">{t("messages.auditDetail.eventStatus")}</Th>
                        <Td>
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
                        </Td>
                        <Th scope="row">{t("messages.auditDetail.matchResult")}</Th>
                        <Td mono>{detail.event.matchResult ?? "—"}</Td>
                      </Tr>
                      <Tr>
                        <Th scope="row">{t("messages.auditDetail.actorSnapshot")}</Th>
                        <Td mono>{detail.event.actorSnapshot ?? "—"}</Td>
                        <Th scope="row">{t("messages.auditDetail.formKey")}</Th>
                        <Td mono>{detail.event.formKey ?? "—"}</Td>
                      </Tr>
                      <Tr>
                        <Th scope="row">{t("messages.auditDetail.matchError")}</Th>
                        <Td style={{ color: "var(--kx-fg-muted)" }}>
                          {detail.event.matchError ?? "—"}
                        </Td>
                        <Th scope="row">{t("messages.auditDetail.taskId")}</Th>
                        <Td mono>{detail.event.taskId ?? "—"}</Td>
                      </Tr>
                    </TBody>
                  </Table>
                )}
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.auditDetail.sectionAttempts")}
                </span>
                {detail.attempts.length === 0 ? (
                  <Empty text={t("messages.auditDetail.attemptsEmpty")} />
                ) : (
                  <Table>
                    <THead>
                      <Tr>
                        <Th>{t("messages.auditDetail.attemptCol")}</Th>
                        <Th>{t("messages.audit.colStatus")}</Th>
                        <Th>errorCode</Th>
                        <Th>{t("messages.channelDetail.healthColDetail")}</Th>
                        <Th>{t("messages.audit.colSentAt")}</Th>
                      </Tr>
                    </THead>
                    <TBody>
                      {detail.attempts.map((attempt) => (
                        <Tr key={attempt.attemptNo}>
                          <Td>{t("messages.auditDetail.attemptNo", { n: attempt.attemptNo })}</Td>
                          <Td>
                            <Tag tone={attempt.result === "SUCCESS" ? "success" : "danger"} dot>
                              {t(
                                attempt.result === "SUCCESS"
                                  ? "messages.auditDetail.attemptSuccess"
                                  : "messages.auditDetail.attemptFail",
                              )}
                            </Tag>
                          </Td>
                          <Td mono>{attempt.errorCode ?? "—"}</Td>
                          <Td style={{ color: "var(--kx-fg-muted)" }}>
                            {attempt.errorMessage ?? "—"}
                          </Td>
                          <Td style={{ color: "var(--kx-fg-muted)" }}>{attempt.sentAt}</Td>
                        </Tr>
                      ))}
                    </TBody>
                  </Table>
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
