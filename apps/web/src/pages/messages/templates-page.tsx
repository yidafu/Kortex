import { Button, Dialog, Empty, Input, Tag, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { errText, useMessageTemplates, useMessageTemplateMutations } from "./api";
import type { MessageTemplate, MessageTemplateUpsert } from "./api-types";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 模板清单页（/messages/templates——每键最新版投影；渠道差异化多版本形态）。
// 新建 = 同键草稿版本自动递增（不开放指定）；编辑/发布/测试发送进编辑器页。

export function TemplatesListPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [channelKey, setChannelKey] = useState("");
  const [createOpen, setCreateOpen] = useState(false);
  const [opError, setOpError] = useState("");

  const templatesQuery = useMessageTemplates(channelKey);
  const rows = templatesQuery.data?.items ?? [];

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.templates.crumb")} current={t("messages.templates.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          <div {...stylex.props(pageStyles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("messages.templates.createTemplate")}
            </Button>
            <Input
              value={channelKey}
              onChange={setChannelKey}
              placeholder={t("messages.templates.filterChannel")}
              ariaLabel={t("messages.templates.filterChannel")}
              size="sm"
            />
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {templatesQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("messages.templates.empty")} />
            ) : (
              <table {...stylex.props(pageStyles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.templates.colTemplateKey")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.templates.colVersion")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.templates.colChannel")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.templates.colTitle")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.templates.colStatus")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.updatedCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((template: MessageTemplate) => (
                    <tr key={`${template.templateKey}:${template.version}`}>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {template.templateKey}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        v{template.version}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {template.channelKey}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                        {template.title}
                      </td>
                      <td>
                        <Tag tone={template.status === "PUBLISHED" ? "success" : "draft"} dot>
                          {t(
                            template.status === "PUBLISHED"
                              ? "messages.templates.statusPublished"
                              : "messages.templates.statusDraft",
                          )}
                        </Tag>
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                        {template.updateTime ?? "—"}
                      </td>
                      <td>
                        <div {...stylex.props(pageStyles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => {
                              void navigate({
                                to: "/messages/templates/$templateKey",
                                params: { templateKey: template.templateKey },
                              });
                            }}
                          >
                            {t("messages.common.edit")}
                          </Button>
                        </div>
                      </td>
                    </tr>
                  ))}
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
      {createOpen && (
        <TemplateCreateDialog
          defaultChannel={channelKey.trim()}
          onClose={() => setCreateOpen(false)}
          onError={setOpError}
        />
      )}
    </div>
  );
}

/** 表单弹框（footer/错误位统一——创建/编辑共用基座） */
function FormDialog({
  title,
  hint,
  onClose,
  onSubmit,
  submitting,
  error,
  children,
}: {
  title: string;
  hint?: string;
  onClose: () => void;
  onSubmit: () => void;
  submitting: boolean;
  error: string;
  children: ReactNode;
}) {
  ensureMessagesStrings();
  const { t } = useTranslation();
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={title}
      hint={hint}
      width={560}
      footer={
        <div {...stylex.props(pageStyles.footer)}>
          <Button variant="secondary" onClick={onClose}>
            {t("messages.common.cancel")}
          </Button>
          <Button variant="primary" disabled={submitting} onClick={onSubmit}>
            {t("messages.common.save")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(pageStyles.stack)}>{children}</div>
      {error !== "" && (
        <div {...stylex.props(pageStyles.error)} role="alert">
          {error}
        </div>
      )}
    </Dialog>
  );
}

function TemplateCreateDialog({
  defaultChannel,
  onClose,
  onError,
}: {
  defaultChannel: string;
  onClose: () => void;
  onError: (message: string) => void;
}) {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { create } = useMessageTemplateMutations();
  const [templateKey, setTemplateKey] = useState("");
  const [channelKey, setChannelKey] = useState(defaultChannel);
  const [title, setTitle] = useState("");
  const [body, setBody] = useState("");
  const [error, setError] = useState("");

  async function submit(): Promise<void> {
    setError("");
    if (templateKey.trim() === "") {
      setError(t("messages.common.keyRequired"));
      return;
    }
    const payload: MessageTemplateUpsert = {
      templateKey: templateKey.trim(),
      channelKey: channelKey.trim(),
      title,
      body,
    };
    try {
      const created = await create.mutateAsync(payload);
      onClose();
      void navigate({
        to: "/messages/templates/$templateKey",
        params: { templateKey: created.templateKey },
      });
    } catch (e) {
      setError(errText(e));
      onError(errText(e));
    }
  }

  return (
    <FormDialog
      title={t("messages.templates.createTemplate")}
      hint={t("messages.templates.versionAutoNote")}
      onClose={onClose}
      onSubmit={() => void submit()}
      submitting={create.isPending}
      error={error}
    >
      <div {...stylex.props(pageStyles.formField)}>
        <span {...stylex.props(pageStyles.fieldLabel)}>
          {t("messages.templates.colTemplateKey")}
        </span>
        <Input
          value={templateKey}
          onChange={setTemplateKey}
          ariaLabel={t("messages.templates.colTemplateKey")}
          mono
          size="sm"
        />
      </div>
      <div {...stylex.props(pageStyles.formField)}>
        <span {...stylex.props(pageStyles.fieldLabel)}>{t("messages.templates.colChannel")}</span>
        <Input
          value={channelKey}
          onChange={setChannelKey}
          placeholder="in-site"
          ariaLabel={t("messages.templates.colChannel")}
          mono
          size="sm"
        />
      </div>
      <div {...stylex.props(pageStyles.formField)}>
        <span {...stylex.props(pageStyles.fieldLabel)}>
          {t("messages.templateEditor.titleLabel")}
        </span>
        <Input
          value={title}
          onChange={setTitle}
          ariaLabel={t("messages.templateEditor.titleLabel")}
          size="sm"
        />
      </div>
      <div {...stylex.props(pageStyles.formField)}>
        <span {...stylex.props(pageStyles.fieldLabel)}>
          {t("messages.templateEditor.bodyLabel")}
        </span>
        <Textarea
          value={body}
          onChange={setBody}
          ariaLabel={t("messages.templateEditor.bodyLabel")}
          rows={4}
        />
      </div>
    </FormDialog>
  );
}
