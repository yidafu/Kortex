import {
  Button,
  Dialog,
  Empty,
  Input,
  PageHeader,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
  Tag,
  Textarea,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { errText, useMessageTemplates, useMessageTemplateMutations } from "./api";
import type { MessageTemplate, MessageTemplateUpsert } from "./api-types";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";
import { fmtDateTime } from "../../lib/fmt";

// 模板清单页（/admin/messages/templates——每键最新版投影；渠道差异化多版本形态）。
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
  const total = templatesQuery.data?.total ?? 0;

  return (
    <div {...stylex.props(pageStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.messages.templates")}
        desc={t("messages.common.totalRows", { total })}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("messages.templates.createTemplate")}
          </Button>
        }
      />
      <div {...stylex.props(pageStyles.content)}>
        <div>
          <div {...stylex.props(pageStyles.toolrow)}>
            <Input
              value={channelKey}
              onChange={setChannelKey}
              placeholder={t("messages.templates.filterChannel")}
              ariaLabel={t("messages.templates.filterChannel")}
              width={180}
              size="sm"
            />
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {templatesQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("messages.templates.empty")} />
            ) : (
              <Table>
                <THead>
                  <Tr>
                    <Th>{t("messages.templates.colTemplateKey")}</Th>
                    <Th>{t("messages.templates.colVersion")}</Th>
                    <Th>{t("messages.templates.colChannel")}</Th>
                    <Th>{t("messages.templates.colTitle")}</Th>
                    <Th>{t("messages.templates.colStatus")}</Th>
                    <Th>{t("messages.common.updatedCol")}</Th>
                    <Th>{t("messages.common.opCol")}</Th>
                  </Tr>
                </THead>
                <TBody>
                  {rows.map((template: MessageTemplate) => (
                    <Tr key={`${template.templateKey}:${template.version}`}>
                      <Td mono>{template.templateKey}</Td>
                      <Td mono>v{template.version}</Td>
                      <Td mono>{template.channelKey}</Td>
                      <Td style={{ fontWeight: 500 }}>{template.title}</Td>
                      <Td>
                        <Tag tone={template.status === "PUBLISHED" ? "success" : "draft"} dot>
                          {t(
                            template.status === "PUBLISHED"
                              ? "messages.templates.statusPublished"
                              : "messages.templates.statusDraft",
                          )}
                        </Tag>
                      </Td>
                      <Td style={{ color: "var(--kx-fg-muted)" }}>
                        {fmtDateTime(template.updateTime)}
                      </Td>
                      <Td>
                        <div {...stylex.props(pageStyles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => {
                              void navigate({
                                to: "/admin/messages/templates/$templateKey",
                                params: { templateKey: template.templateKey },
                              });
                            }}
                          >
                            {t("messages.common.edit")}
                          </Button>
                        </div>
                      </Td>
                    </Tr>
                  ))}
                </TBody>
              </Table>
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
        to: "/admin/messages/templates/$templateKey",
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
