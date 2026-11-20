import { Button, Dialog, Empty, Input, Tag, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, isNotFound, useMessageTemplate, useMessageTemplateMutations } from "./api";
import type { MessageTemplateUpsert, TestSendResult } from "./api-types";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 模板编辑器（/messages/templates/$templateKey——仅 DRAFT 可编辑 40971；发布版本冻结；
// test-send 渲染结果回显（宽松预览态——未知键保留原样）+ 渠道 errorCode 诊断）。

export function TemplateEditorPage() {
  const { templateKey } = useParams({ from: "/messages/templates/$templateKey" });
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const templateQuery = useMessageTemplate(templateKey);
  const { update, publish } = useMessageTemplateMutations();

  const [title, setTitle] = useState<string | null>(null);
  const [body, setBody] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [saved, setSaved] = useState(false);
  const [publishedVersion, setPublishedVersion] = useState<number | null>(null);
  const [testOpen, setTestOpen] = useState(false);

  const template = templateQuery.data;
  const draft = template !== undefined && template.status === "DRAFT";

  if (templateQuery.isError) {
    return (
      <div {...stylex.props(pageStyles.page)}>
        <CrumbBar segment={t("messages.templates.crumb")} current={t("messages.templates.title")} />
        <div {...stylex.props(pageStyles.panel)}>
          <div {...stylex.props(pageStyles.inner)}>
            <div {...stylex.props(pageStyles.block)}>
              <Empty
                text={
                  isNotFound(templateQuery.error)
                    ? t("messages.common.notFound")
                    : t("messages.templateEditor.loadFailed")
                }
              />
              <div>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    void navigate({ to: "/messages/templates" });
                  }}
                >
                  {t("messages.templateEditor.backToList")}
                </Button>
              </div>
            </div>
          </div>
        </div>
      </div>
    );
  }

  if (template !== undefined && title === null) {
    // 载荷回填（数据到达帧就地初始化——set-state-in-effect 硬错禁 effect 写态）
    setTitle(template.title);
    setBody(template.body);
  }

  async function save(): Promise<void> {
    if (template === undefined || title === null || body === null) return;
    setError("");
    if (title.trim() === "") {
      setError(t("messages.common.nameRequired"));
      return;
    }
    const payload: MessageTemplateUpsert = {
      templateKey: template.templateKey,
      channelKey: template.channelKey,
      title,
      body,
    };
    try {
      await update.mutateAsync({ templateKey: template.templateKey, body: payload });
      setSaved(true);
    } catch (e) {
      setError(errText(e));
    }
  }

  async function publishNow(): Promise<void> {
    if (template === undefined) return;
    setError("");
    try {
      const published = await publish.mutateAsync(template.templateKey);
      setPublishedVersion(published.version);
    } catch (e) {
      setError(errText(e));
    }
  }

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar
        segment={
          <Button
            size="sm"
            variant="ghost"
            onClick={() => void navigate({ to: "/messages/templates" })}
          >
            {t("messages.templateEditor.backToList")}
          </Button>
        }
        current={t("messages.templateEditor.title", {
          templateKey,
          version: template?.version ?? 0,
        })}
      />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          {template === undefined || title === null || body === null ? (
            <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
          ) : (
            <div {...stylex.props(pageStyles.stack)}>
              <div {...stylex.props(pageStyles.toolrow)}>
                <Tag tone={draft ? "draft" : "success"} dot>
                  {t(
                    draft ? "messages.templates.statusDraft" : "messages.templates.statusPublished",
                  )}
                </Tag>
                {!draft && (
                  <span {...stylex.props(pageStyles.hint)}>
                    {t("messages.templateEditor.draftOnly")}
                  </span>
                )}
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <div {...stylex.props(pageStyles.formGrid)}>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.templates.colChannel")}
                    </span>
                    <Input
                      value={template.channelKey}
                      onChange={() => undefined}
                      disabled
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.templates.colVersion")}
                    </span>
                    <Input
                      value={`v${template.version}`}
                      onChange={() => undefined}
                      disabled
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.templateEditor.titleLabel")}
                    </span>
                    <Input
                      value={title}
                      onChange={(value) => {
                        setTitle(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.templateEditor.titleLabel")}
                      disabled={!draft}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.templateEditor.bodyLabel")}
                    </span>
                    <Textarea
                      value={body}
                      onChange={(value) => {
                        setBody(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.templateEditor.bodyLabel")}
                      disabled={!draft}
                      rows={6}
                    />
                  </div>
                </div>
              </div>
              <div {...stylex.props(pageStyles.toolrow)}>
                <Button
                  variant="primary"
                  disabled={!draft || update.isPending}
                  onClick={() => void save()}
                >
                  {t("messages.common.save")}
                </Button>
                <Button
                  variant="secondary"
                  disabled={!draft || publish.isPending}
                  onClick={() => void publishNow()}
                >
                  {t("messages.rules.publish")}
                </Button>
                <Button variant="secondary" onClick={() => setTestOpen(true)}>
                  {t("messages.templateEditor.testSend")}
                </Button>
                {saved && (
                  <span {...stylex.props(pageStyles.hint)}>{t("messages.templates.saved")}</span>
                )}
                {publishedVersion !== null && (
                  <span {...stylex.props(pageStyles.hint)}>
                    {t("messages.templates.publishedOk", { version: publishedVersion })}
                  </span>
                )}
              </div>
              {error !== "" && (
                <div {...stylex.props(pageStyles.error)} role="alert">
                  {error}
                </div>
              )}
            </div>
          )}
        </div>
      </div>
      {testOpen && <TestSendDialog templateKey={templateKey} onClose={() => setTestOpen(false)} />}
    </div>
  );
}

function TestSendDialog({ templateKey, onClose }: { templateKey: string; onClose: () => void }) {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const { testSend } = useMessageTemplateMutations();
  const [recipientId, setRecipientId] = useState("");
  const [contextText, setContextText] = useState("{}");
  const [result, setResult] = useState<TestSendResult | null>(null);
  const [error, setError] = useState("");

  async function send(): Promise<void> {
    setError("");
    let sampleContext: Record<string, unknown> = {};
    const trimmed = contextText.trim();
    if (trimmed !== "") {
      try {
        const parsed: unknown = JSON.parse(trimmed);
        if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
          setError(t("messages.templateEditor.contextInvalid"));
          return;
        }
        sampleContext = parsed as Record<string, unknown>;
      } catch {
        setError(t("messages.templateEditor.contextInvalid"));
        return;
      }
    }
    try {
      const sent = await testSend.mutateAsync({
        templateKey,
        body: { recipientId: recipientId.trim(), sampleContext },
      });
      setResult(sent);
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
      title={t("messages.templateEditor.testSendTitle", { templateKey })}
      hint={t("messages.templateEditor.contextHint")}
      width={640}
      footer={
        <div {...stylex.props(pageStyles.footer)}>
          <Button variant="secondary" onClick={onClose}>
            {t("messages.templateEditor.close")}
          </Button>
          <Button variant="primary" disabled={testSend.isPending} onClick={() => void send()}>
            {t("messages.templateEditor.send")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(pageStyles.stack)}>
        <div {...stylex.props(pageStyles.formField)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>
            {t("messages.templateEditor.recipientLabel")}
          </span>
          <Input
            value={recipientId}
            onChange={setRecipientId}
            ariaLabel={t("messages.templateEditor.recipientLabel")}
            mono
            size="sm"
          />
        </div>
        <div {...stylex.props(pageStyles.formField)}>
          <span {...stylex.props(pageStyles.fieldLabel)}>
            {t("messages.templateEditor.contextLabel")}
          </span>
          <Textarea
            value={contextText}
            onChange={setContextText}
            ariaLabel={t("messages.templateEditor.contextLabel")}
            mono
            rows={4}
          />
        </div>
        {result !== null && (
          <div {...stylex.props(pageStyles.stack)}>
            <span {...stylex.props(pageStyles.sectionTitle)}>
              {t("messages.templateEditor.resultTitle")}
            </span>
            <span {...stylex.props(pageStyles.hint)}>
              {result.success
                ? t("messages.templateEditor.resultOk")
                : t("messages.templateEditor.resultFail", { code: result.errorCode ?? "—" })}
            </span>
            <div {...stylex.props(pageStyles.formField)}>
              <span {...stylex.props(pageStyles.fieldLabel)}>
                {t("messages.templateEditor.resultColTitle")}
              </span>
              <Input
                value={result.title}
                onChange={() => undefined}
                disabled
                ariaLabel={t("messages.templateEditor.resultColTitle")}
                size="sm"
              />
            </div>
            <div {...stylex.props(pageStyles.formField)}>
              <span {...stylex.props(pageStyles.fieldLabel)}>
                {t("messages.templateEditor.resultColBody")}
              </span>
              <Textarea
                value={result.body}
                onChange={() => undefined}
                readOnly
                ariaLabel={t("messages.templateEditor.resultColBody")}
                rows={4}
              />
            </div>
          </div>
        )}
        {error !== "" && (
          <div {...stylex.props(pageStyles.error)} role="alert">
            {error}
          </div>
        )}
      </div>
    </Dialog>
  );
}
