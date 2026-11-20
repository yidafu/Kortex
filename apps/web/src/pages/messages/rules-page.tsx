import { Button, Dialog, Empty, Input, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, useMessageRules, useMessageRuleMutations } from "./api";
import type { MessageRule, MessageRuleUpsert } from "./api-types";
import { CrumbBar } from "./crumb";
import { messageEventOptions } from "./events";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 通知规则清单页（/messages/rules——设计文档 §4.1；后端 N2 已就绪）。
// 状态与发布两轴正交：status=ENABLED/DISPLAYED；published 判据 = lockedTemplateVersion 非空。
// 行操作 = 编辑（→ /messages/rules/$ruleKey 全量编辑器）/ 发布（锁定模板版本）/ 启停（40972 未发布拒）。

const statusOptions = [
  { value: "", label: "-" },
  { value: "ENABLED", label: "ENABLED" },
  { value: "DISABLED", label: "DISABLED" },
];

export function RulesListPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [eventType, setEventType] = useState("");
  const [status, setStatus] = useState<"" | "ENABLED" | "DISABLED">("");
  const [createOpen, setCreateOpen] = useState(false);
  const [opError, setOpError] = useState("");

  const rulesQuery = useMessageRules({ eventType, status });
  const { publish, enable, disable } = useMessageRuleMutations();
  const rows = rulesQuery.data?.items ?? [];

  async function withOpError(action: () => Promise<unknown>): Promise<void> {
    setOpError("");
    try {
      await action();
    } catch (e) {
      setOpError(errText(e));
    }
  }

  function toggleStatus(rule: MessageRule): void {
    if (rule.status === "ENABLED") {
      void withOpError(() => disable.mutateAsync(rule.ruleKey));
      return;
    }
    if (rule.lockedTemplateVersion === null || rule.lockedTemplateVersion === undefined) {
      setOpError(t("messages.rules.enableBlocked"));
      return;
    }
    void withOpError(() => enable.mutateAsync(rule.ruleKey));
  }

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.rules.crumb")} current={t("messages.rules.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          <div {...stylex.props(pageStyles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("messages.rules.createRule")}
            </Button>
            <Input
              value={eventType}
              onChange={setEventType}
              placeholder={t("messages.rules.filterEvent")}
              ariaLabel={t("messages.rules.filterEvent")}
              size="sm"
            />
            <Select
              value={status}
              onChange={(value) => setStatus(value as "" | "ENABLED" | "DISABLED")}
              options={statusOptions}
              ariaLabel={t("messages.rules.filterStatus")}
              placeholder={t("messages.rules.filterStatus")}
              size="sm"
            />
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {rulesQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("messages.rules.empty")} />
            ) : (
              <table {...stylex.props(pageStyles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.rules.colRuleKey")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.nameCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.rules.colEvent")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.rules.colScope")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.rules.colRecipients")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.rules.colSendMode")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.rules.colVersion")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.enabledCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((rule: MessageRule) => {
                    const published =
                      rule.lockedTemplateVersion !== null &&
                      rule.lockedTemplateVersion !== undefined;
                    return (
                      <tr key={rule.ruleKey}>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {rule.ruleKey}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                          {rule.name}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                          {rule.eventType}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd)}>
                          {rule.scopeFormKey === null || rule.scopeFormKey === undefined ? (
                            t("messages.rules.scopeAll")
                          ) : (
                            <span {...stylex.props(pageStyles.mono)}>
                              {t("messages.rules.scopeForm", { formKey: rule.scopeFormKey })}
                            </span>
                          )}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd)}>
                          {rule.ccRules !== null &&
                          rule.ccRules !== undefined &&
                          rule.ccRules.length > 0
                            ? t("messages.rules.recipientsSummaryWithCc", {
                                count: rule.recipientRules.length,
                              })
                            : t("messages.rules.recipientsSummary", {
                                count: rule.recipientRules.length,
                              })}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd)}>
                          {rule.sendMode === "MERGE"
                            ? t("messages.rules.sendModeMERGE", { sec: rule.mergeWindowSec ?? 0 })
                            : t("messages.rules.sendModeIMMEDIATE")}
                        </td>
                        <td {...stylex.props(pageStyles.colsTd)}>
                          {published ? (
                            <span {...stylex.props(pageStyles.mono)}>
                              {t("messages.rules.published", {
                                version: rule.version,
                                locked: rule.lockedTemplateVersion ?? 0,
                              })}
                            </span>
                          ) : (
                            <span {...stylex.props(pageStyles.muted)}>
                              {t("messages.rules.notPublished")}
                            </span>
                          )}
                        </td>
                        <td>
                          <Tag tone={rule.status === "ENABLED" ? "success" : "muted"} dot>
                            {t(
                              rule.status === "ENABLED"
                                ? "messages.common.enabled"
                                : "messages.common.disabled",
                            )}
                          </Tag>
                        </td>
                        <td>
                          <div {...stylex.props(pageStyles.opsRow)}>
                            <Button
                              size="sm"
                              variant="secondary"
                              onClick={() => {
                                void navigate({
                                  to: "/messages/rules/$ruleKey",
                                  params: { ruleKey: rule.ruleKey },
                                });
                              }}
                            >
                              {t("messages.common.edit")}
                            </Button>
                            <Button
                              size="sm"
                              variant="secondary"
                              disabled={publish.isPending}
                              onClick={() =>
                                void withOpError(() => publish.mutateAsync(rule.ruleKey))
                              }
                            >
                              {t("messages.rules.publish")}
                            </Button>
                            <Button
                              size="sm"
                              variant="secondary"
                              disabled={enable.isPending || disable.isPending}
                              onClick={() => toggleStatus(rule)}
                            >
                              {t(
                                rule.status === "ENABLED"
                                  ? "messages.common.disable"
                                  : "messages.common.enable",
                              )}
                            </Button>
                          </div>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            )}
          </div>
          {opError !== "" && (
            <div {...stylex.props(pageStyles.error)} role="alert">
              {opError}
            </div>
          )}
        </div>
      </div>
      {createOpen && <RuleCreateDialog onClose={() => setCreateOpen(false)} />}
    </div>
  );
}

/** 新建对话框（初始 DISABLED；完整 recipientRules 编辑进编辑器页——创建默认接收人 = 发起人） */
function RuleCreateDialog({ onClose }: { onClose: () => void }) {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const { create } = useMessageRuleMutations();
  const [ruleKey, setRuleKey] = useState("");
  const [name, setName] = useState("");
  const [eventType, setEventType] = useState("");
  const [channelKey, setChannelKey] = useState("");
  const [templateKey, setTemplateKey] = useState("");
  const [error, setError] = useState("");

  async function submit(): Promise<void> {
    setError("");
    if (ruleKey.trim() === "") {
      setError(t("messages.common.keyRequired"));
      return;
    }
    if (name.trim() === "") {
      setError(t("messages.common.nameRequired"));
      return;
    }
    if (eventType === "") {
      setError(t("messages.ruleEditor.eventRequired"));
      return;
    }
    const body: MessageRuleUpsert = {
      ruleKey: ruleKey.trim(),
      name: name.trim(),
      eventType,
      channelKey: channelKey.trim(),
      templateKey: templateKey.trim(),
      recipientRules: [{ type: "initiator" }],
      ccRules: null,
      sendMode: "IMMEDIATE",
      mergeWindowSec: null,
    };
    try {
      await create.mutateAsync(body);
      onClose();
    } catch (e) {
      setError(errText(e));
    }
  }

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t("messages.rules.createRule")}
      hint={t("messages.rules.eventImmutableHint")}
      width={520}
      footer={
        <div {...stylex.props(pageStyles.footer)}>
          <Button variant="secondary" onClick={onClose}>
            {t("messages.common.cancel")}
          </Button>
          <Button variant="primary" disabled={create.isPending} onClick={() => void submit()}>
            {t("messages.common.create")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(pageStyles.formGrid)}>
        <div {...stylex.props(pageStyles.formField)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>{t("messages.rules.colRuleKey")}</span>
          <Input
            value={ruleKey}
            onChange={setRuleKey}
            placeholder="sla-deadline-urge"
            mono
            size="sm"
          />
        </div>
        <div {...stylex.props(pageStyles.formField)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>{t("messages.common.nameCol")}</span>
          <Input
            value={name}
            onChange={setName}
            ariaLabel={t("messages.common.nameCol")}
            size="sm"
          />
        </div>
        <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>
            {t("messages.ruleEditor.eventLabel")}
          </span>
          <Select
            value={eventType}
            onChange={setEventType}
            options={messageEventOptions}
            ariaLabel={t("messages.ruleEditor.eventLabel")}
            placeholder={t("messages.ruleEditor.eventLabel")}
            size="sm"
          />
        </div>
        <div {...stylex.props(pageStyles.formField)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>{t("messages.common.channelCol")}</span>
          <Input
            value={channelKey}
            onChange={setChannelKey}
            placeholder="in-site"
            ariaLabel={t("messages.common.channelCol")}
            mono
            size="sm"
          />
        </div>
        <div {...stylex.props(pageStyles.formField)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>{t("messages.common.templateCol")}</span>
          <Input
            value={templateKey}
            onChange={setTemplateKey}
            ariaLabel={t("messages.common.templateCol")}
            mono
            size="sm"
          />
        </div>
      </div>
      {error !== "" && (
        <div {...stylex.props(pageStyles.error)} role="alert">
          {error}
        </div>
      )}
    </Dialog>
  );
}
