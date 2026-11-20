import { Button, Empty, Input, Select, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, isNotFound, useMessageRule, useMessageRuleMutations } from "./api";
import type { MessageRuleUpsert, RecipientRule } from "./api-types";
import { CrumbBar } from "./crumb";
import { messageEventOptions } from "./events";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 规则编辑器（/messages/rules/$ruleKey——RecipientRule oneOf 判别渲染，设计文档 §4.1 七分支表单）。
// 判别键切换 = schema oneOf discriminator 驱动：每分支只渲染该形态携带字段；
// 保存 = PUT 全量载荷 + versionNo 乐观锁（冲突 409 回显）；ruleKey/eventType 创建后不可改（422 拒回显）。

const styles = stylex.create({
  branchBox: {
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "dashed",
    borderWidth: 1,
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    padding: 8,
  },
});

/** 接收人规则编辑草稿（分支字段按形态拆平——判别键切换只渲染携带字段） */
interface RecipientDraft {
  type: RecipientRule["type"];
  /** fixed_users：逗号分隔 */
  usersText: string;
  /** dispatch_result.roleKey / org_role.roleKey */
  roleKey: string;
  /** org_role.orgKey */
  orgKey: string;
  /** expression.script */
  script: string;
}

const recipientTypeOptions = [
  { value: "initiator", label: "rtInitiator" },
  { value: "fixed_users", label: "rtFixedUsers" },
  { value: "task_assignee", label: "rtTaskAssignee" },
  { value: "task_candidates", label: "rtTaskCandidates" },
  { value: "dispatch_result", label: "rtDispatchResult" },
  { value: "org_role", label: "rtOrgRole" },
  { value: "expression", label: "rtExpression" },
] as const;

const emptyDraft: RecipientDraft = {
  type: "initiator",
  usersText: "",
  roleKey: "",
  orgKey: "",
  script: "",
};

function draftOf(rule: RecipientRule): RecipientDraft {
  if (rule.type === "fixed_users")
    return { ...emptyDraft, type: rule.type, usersText: rule.users.join(", ") };
  if (rule.type === "dispatch_result")
    return { ...emptyDraft, type: rule.type, roleKey: rule.roleKey };
  if (rule.type === "org_role")
    return { ...emptyDraft, type: rule.type, orgKey: rule.orgKey, roleKey: rule.roleKey };
  if (rule.type === "expression") return { ...emptyDraft, type: rule.type, script: rule.script };
  return { ...emptyDraft, type: rule.type };
}

/** 草稿 → wire 形态（分支缺字段返回校验文案——42220 构造期校验前端预检） */
function toRule(draft: RecipientDraft, t: (key: string) => string): RecipientRule | string {
  const type = draft.type;
  if (type === "fixed_users") {
    const users = draft.usersText
      .split(",")
      .map((item) => item.trim())
      .filter((item) => item !== "");
    if (users.length === 0) return t("messages.ruleEditor.usersRequired");
    return { type, users };
  }
  if (type === "dispatch_result") {
    const roleKey = draft.roleKey.trim();
    if (roleKey === "") return t("messages.ruleEditor.roleKeyRequired");
    return { type, roleKey };
  }
  if (type === "org_role") {
    const orgKey = draft.orgKey.trim();
    const roleKey = draft.roleKey.trim();
    if (orgKey === "" || roleKey === "") return t("messages.ruleEditor.orgRoleRequired");
    return { type, orgKey, roleKey };
  }
  if (type === "expression") {
    const script = draft.script.trim();
    if (script === "") return t("messages.ruleEditor.scriptRequired");
    return { type, script };
  }
  return { type };
}

function RecipientEditor({
  title,
  addLabel,
  drafts,
  onChange,
  testIdPrefix,
}: {
  title: string;
  addLabel: string;
  drafts: RecipientDraft[];
  onChange: (next: RecipientDraft[]) => void;
  testIdPrefix: string;
}) {
  ensureMessagesStrings();
  const { t } = useTranslation();
  function updateAt(index: number, patch: Partial<RecipientDraft>): void {
    onChange(drafts.map((draft, i) => (i === index ? { ...draft, ...patch } : draft)));
  }
  function switchType(index: number, nextType: RecipientRule["type"]): void {
    // 判别键切换：重置为新形态空草稿（旧分支字段不残留）
    onChange(drafts.map((draft, i) => (i === index ? { ...emptyDraft, type: nextType } : draft)));
  }
  function removeAt(index: number): void {
    onChange(drafts.filter((_, i) => i !== index));
  }
  return (
    <div {...stylex.props(pageStyles.stack)}>
      <span {...stylex.props(pageStyles.sectionTitle)}>{title}</span>
      {drafts.map((draft, index) => (
        <div key={index} {...stylex.props(pageStyles.recipientCard)}>
          <div {...stylex.props(pageStyles.recipientRow)}>
            <div {...stylex.props(pageStyles.formField, pageStyles.typeBox)}>
              <span {...stylex.props(pageStyles.fieldLabel)}>
                {t("messages.ruleEditor.recipientTypeLabel")}
              </span>
              <Select
                value={draft.type}
                onChange={(value) => switchType(index, value as RecipientRule["type"])}
                options={recipientTypeOptions.map((option) => ({
                  value: option.value,
                  label: t(`messages.ruleEditor.${option.label}`),
                }))}
                ariaLabel={`${t("messages.ruleEditor.recipientTypeLabel")} ${index + 1}`}
                size="sm"
              />
            </div>
            <Button size="sm" variant="secondary" onClick={() => removeAt(index)}>
              {t("messages.ruleEditor.recipientRemove")}
            </Button>
          </div>
          <div
            {...stylex.props(styles.branchBox)}
            data-testid={`${testIdPrefix}-branch-${draft.type}`}
          >
            {draft.type === "fixed_users" && (
              <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                <span {...stylex.props(pageStyles.fieldLabel)}>
                  {t("messages.ruleEditor.usersLabel")}
                </span>
                <Input
                  value={draft.usersText}
                  onChange={(value) => updateAt(index, { usersText: value })}
                  ariaLabel={`${t("messages.ruleEditor.usersLabel")} ${index + 1}`}
                  mono
                  size="sm"
                />
              </div>
            )}
            {draft.type === "dispatch_result" && (
              <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                <span {...stylex.props(pageStyles.fieldLabel)}>
                  {t("messages.ruleEditor.roleKeyLabel")}
                </span>
                <Input
                  value={draft.roleKey}
                  onChange={(value) => updateAt(index, { roleKey: value })}
                  ariaLabel={`${t("messages.ruleEditor.roleKeyLabel")} ${index + 1}`}
                  mono
                  size="sm"
                />
              </div>
            )}
            {draft.type === "org_role" && (
              <>
                <div {...stylex.props(pageStyles.formField)}>
                  <span {...stylex.props(pageStyles.fieldLabel)}>
                    {t("messages.ruleEditor.orgKeyLabel")}
                  </span>
                  <Input
                    value={draft.orgKey}
                    onChange={(value) => updateAt(index, { orgKey: value })}
                    ariaLabel={`${t("messages.ruleEditor.orgKeyLabel")} ${index + 1}`}
                    mono
                    size="sm"
                  />
                </div>
                <div {...stylex.props(pageStyles.formField)}>
                  <span {...stylex.props(pageStyles.fieldLabel)}>
                    {t("messages.ruleEditor.orgRoleKeyLabel")}
                  </span>
                  <Input
                    value={draft.roleKey}
                    onChange={(value) => updateAt(index, { roleKey: value })}
                    ariaLabel={`${t("messages.ruleEditor.orgRoleKeyLabel")} ${index + 1}`}
                    mono
                    size="sm"
                  />
                </div>
              </>
            )}
            {draft.type === "expression" && (
              <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                <span {...stylex.props(pageStyles.fieldLabel)}>
                  {t("messages.ruleEditor.scriptLabel")}
                </span>
                <Textarea
                  value={draft.script}
                  onChange={(value) => updateAt(index, { script: value })}
                  placeholder={t("messages.ruleEditor.scriptPlaceholder")}
                  ariaLabel={`${t("messages.ruleEditor.scriptLabel")} ${index + 1}`}
                  mono
                  rows={3}
                />
              </div>
            )}
            {(draft.type === "initiator" ||
              draft.type === "task_assignee" ||
              draft.type === "task_candidates") && (
              <span {...stylex.props(pageStyles.hint)}>
                {t(
                  `messages.ruleEditor.${recipientTypeOptions.find((o) => o.value === draft.type)?.label ?? ""}`,
                )}
              </span>
            )}
          </div>
        </div>
      ))}
      <div>
        <Button
          size="sm"
          variant="secondary"
          onClick={() => onChange([...drafts, { ...emptyDraft }])}
        >
          {addLabel}
        </Button>
      </div>
    </div>
  );
}

export function RuleEditorPage() {
  const { ruleKey } = useParams({ from: "/messages/rules/$ruleKey" });
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const ruleQuery = useMessageRule(ruleKey);
  const { update } = useMessageRuleMutations();

  // 载荷回填（null = 未初始化；数据到达帧就地初始化——oxlint set-state-in-effect 硬错
  // 禁 effect 写态，渲染期幂等守卫派生口径照 designer 先例）
  const [name, setName] = useState<string | null>(null);
  const [scopeFormKey, setScopeFormKey] = useState<string | null>(null);
  const [conditionScript, setConditionScript] = useState<string | null>(null);
  const [channelKey, setChannelKey] = useState<string | null>(null);
  const [templateKey, setTemplateKey] = useState<string | null>(null);
  const [sendMode, setSendMode] = useState<"IMMEDIATE" | "MERGE" | null>(null);
  const [mergeWindowText, setMergeWindowText] = useState("");
  const [recipients, setRecipients] = useState<RecipientDraft[] | null>(null);
  const [ccRecipients, setCcRecipients] = useState<RecipientDraft[] | null>(null);
  const [error, setError] = useState("");
  const [saved, setSaved] = useState(false);

  const rule = ruleQuery.data;

  if (ruleQuery.isError) {
    return (
      <div {...stylex.props(pageStyles.page)}>
        <CrumbBar segment={t("messages.rules.crumb")} current={t("messages.rules.title")} />
        <div {...stylex.props(pageStyles.panel)}>
          <div {...stylex.props(pageStyles.inner)}>
            <div {...stylex.props(pageStyles.block)}>
              <Empty
                text={
                  isNotFound(ruleQuery.error)
                    ? t("messages.common.notFound")
                    : t("messages.ruleEditor.loadFailed")
                }
              />
              <div>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    void navigate({ to: "/messages/rules" });
                  }}
                >
                  {t("messages.ruleEditor.backToList")}
                </Button>
              </div>
            </div>
          </div>
        </div>
      </div>
    );
  }

  if (rule !== undefined && name === null) {
    setName(rule.name);
    setScopeFormKey(rule.scopeFormKey ?? "");
    setConditionScript(rule.conditionScript ?? "");
    setChannelKey(rule.channelKey);
    setTemplateKey(rule.templateKey);
    setSendMode(rule.sendMode);
    setMergeWindowText(
      rule.mergeWindowSec === null || rule.mergeWindowSec === undefined
        ? ""
        : String(rule.mergeWindowSec),
    );
    setRecipients(rule.recipientRules.map(draftOf));
    setCcRecipients((rule.ccRules ?? []).map(draftOf));
  }

  async function save(): Promise<void> {
    if (rule === undefined || recipients === null || ccRecipients === null || sendMode === null)
      return;
    setError("");
    const recipientRules: RecipientRule[] = [];
    for (const draft of recipients) {
      const built = toRule(draft, t);
      if (typeof built === "string") {
        setError(built);
        return;
      }
      recipientRules.push(built);
    }
    const ccRules: RecipientRule[] = [];
    for (const draft of ccRecipients) {
      const built = toRule(draft, t);
      if (typeof built === "string") {
        setError(built);
        return;
      }
      ccRules.push(built);
    }
    if (name === null || name.trim() === "") {
      setError(t("messages.common.nameRequired"));
      return;
    }
    const channel = (channelKey ?? "").trim();
    const template = (templateKey ?? "").trim();
    if (channel === "") {
      setError(t("messages.ruleEditor.channelRequired"));
      return;
    }
    if (template === "") {
      setError(t("messages.ruleEditor.templateRequired"));
      return;
    }
    let mergeWindowSec: number | null = null;
    if (sendMode === "MERGE") {
      const parsed = Number(mergeWindowText);
      if (!Number.isFinite(parsed) || parsed <= 0) {
        setError(t("messages.ruleEditor.mergeWindow"));
        return;
      }
      mergeWindowSec = parsed;
    }
    const body: MessageRuleUpsert = {
      ruleKey: rule.ruleKey,
      name: name.trim(),
      eventType: rule.eventType,
      scopeFormKey: (scopeFormKey ?? "").trim() === "" ? null : (scopeFormKey ?? "").trim(),
      conditionScript:
        (conditionScript ?? "").trim() === "" ? null : (conditionScript ?? "").trim(),
      channelKey: channel,
      templateKey: template,
      recipientRules,
      ccRules: ccRules.length === 0 ? null : ccRules,
      sendMode,
      mergeWindowSec,
      version: rule.versionNo,
    };
    try {
      await update.mutateAsync({ ruleKey: rule.ruleKey, body });
      setSaved(true);
    } catch (e) {
      setError(errText(e));
    }
  }

  const loaded = rule !== undefined && name !== null;

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar
        segment={
          <Button
            size="sm"
            variant="ghost"
            onClick={() => void navigate({ to: "/messages/rules" })}
          >
            {t("messages.ruleEditor.backToList")}
          </Button>
        }
        current={t("messages.ruleEditor.titleEdit", { ruleKey })}
      />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          {!loaded ? (
            <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
          ) : (
            <div {...stylex.props(pageStyles.stack)}>
              <div {...stylex.props(pageStyles.block)}>
                <div {...stylex.props(pageStyles.formGrid)}>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.rules.colRuleKey")}
                    </span>
                    <Input
                      value={rule?.ruleKey ?? ""}
                      onChange={() => undefined}
                      disabled
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.ruleEditor.eventLabel")}
                    </span>
                    <Select
                      value={rule?.eventType ?? ""}
                      onChange={() => undefined}
                      options={messageEventOptions}
                      disabled
                      ariaLabel={t("messages.ruleEditor.eventLabel")}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.common.nameCol")}
                    </span>
                    <Input
                      value={name ?? ""}
                      onChange={(value) => {
                        setName(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.common.nameCol")}
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.ruleEditor.scopeFormKey")}
                    </span>
                    <Input
                      value={scopeFormKey ?? ""}
                      onChange={(value) => {
                        setScopeFormKey(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.ruleEditor.scopeFormKey")}
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField, pageStyles.formFullRow)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.ruleEditor.conditionScript")}
                    </span>
                    <Textarea
                      value={conditionScript ?? ""}
                      onChange={(value) => {
                        setConditionScript(value);
                        setSaved(false);
                      }}
                      placeholder="function evaluate(ctx) { return ctx.payload.priority === 'URGENT' }"
                      ariaLabel={t("messages.ruleEditor.conditionScript")}
                      mono
                      rows={3}
                    />
                    <span {...stylex.props(pageStyles.hint)}>
                      {t("messages.ruleEditor.conditionHint")}
                    </span>
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.common.channelCol")}
                    </span>
                    <Input
                      value={channelKey ?? ""}
                      onChange={(value) => {
                        setChannelKey(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.common.channelCol")}
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.common.templateCol")}
                    </span>
                    <Input
                      value={templateKey ?? ""}
                      onChange={(value) => {
                        setTemplateKey(value);
                        setSaved(false);
                      }}
                      ariaLabel={t("messages.common.templateCol")}
                      mono
                      size="sm"
                    />
                  </div>
                  <div {...stylex.props(pageStyles.formField)}>
                    <span {...stylex.props(pageStyles.fieldLabel)}>
                      {t("messages.ruleEditor.sendModeLabel")}
                    </span>
                    <Select
                      value={sendMode ?? "IMMEDIATE"}
                      onChange={(value) => {
                        setSendMode(value as "IMMEDIATE" | "MERGE");
                        setSaved(false);
                      }}
                      options={[
                        { value: "IMMEDIATE", label: t("messages.ruleEditor.sendModeIMMEDIATE") },
                        { value: "MERGE", label: t("messages.ruleEditor.sendModeMERGE") },
                      ]}
                      ariaLabel={t("messages.ruleEditor.sendModeLabel")}
                      size="sm"
                    />
                  </div>
                  {sendMode === "MERGE" && (
                    <div {...stylex.props(pageStyles.formField)}>
                      <span {...stylex.props(pageStyles.fieldLabel)}>
                        {t("messages.ruleEditor.mergeWindow")}
                      </span>
                      <Input
                        value={mergeWindowText}
                        onChange={(value) => {
                          setMergeWindowText(value);
                          setSaved(false);
                        }}
                        type="number"
                        min={1}
                        ariaLabel={t("messages.ruleEditor.mergeWindow")}
                        size="sm"
                      />
                    </div>
                  )}
                </div>
              </div>
              {recipients !== null && (
                <div {...stylex.props(pageStyles.block)}>
                  <RecipientEditor
                    title={t("messages.ruleEditor.recipientTitle")}
                    addLabel={t("messages.ruleEditor.recipientAdd")}
                    drafts={recipients}
                    onChange={(next) => {
                      setRecipients(next);
                      setSaved(false);
                    }}
                    testIdPrefix="recipient"
                  />
                </div>
              )}
              {ccRecipients !== null && (
                <div {...stylex.props(pageStyles.block)}>
                  <RecipientEditor
                    title={t("messages.ruleEditor.ccTitle")}
                    addLabel={t("messages.ruleEditor.ccAdd")}
                    drafts={ccRecipients}
                    onChange={(next) => {
                      setCcRecipients(next);
                      setSaved(false);
                    }}
                    testIdPrefix="cc"
                  />
                </div>
              )}
              <div {...stylex.props(pageStyles.toolrow)}>
                <Button variant="primary" disabled={update.isPending} onClick={() => void save()}>
                  {t("messages.common.save")}
                </Button>
                <span {...stylex.props(pageStyles.hint)}>{t("messages.ruleEditor.saveNote")}</span>
                {saved && (
                  <span {...stylex.props(pageStyles.hint)}>{t("messages.rules.saved")}</span>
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
    </div>
  );
}
