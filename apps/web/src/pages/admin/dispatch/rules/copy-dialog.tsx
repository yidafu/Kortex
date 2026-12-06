// 复制规则弹框（契约 POST /dispatch-rules/{id}/copy——新 rule_key、初始版本 1、草稿）。
// 列表「更多」与详情页头共用。
import { Button, Dialog, Input, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useDispatchRuleMutations, errText, type DispatchRule } from "./api";
import { ensureDispatchRulesStrings } from "./strings";

const styles = stylex.create({
  formCol: { display: "flex", flexDirection: "column", gap: 12 },
  fieldLabel: { color: "var(--kx-fg-muted)", display: "block", fontSize: 12, marginBottom: 4 },
  fieldError: { color: "var(--kx-danger)", fontSize: 12, marginTop: 4 },
  actions: { alignItems: "center", display: "flex", gap: 8, justifyContent: "flex-end" },
});

const KEYPAD_RE = /^[a-z0-9]+(-[a-z0-9]+)*$/;

export function CopyRuleDialog({ rule, onClose }: { rule: DispatchRule; onClose: () => void }) {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const { copy } = useDispatchRuleMutations();
  const [newRuleKey, setNewRuleKey] = useState("");
  const [error, setError] = useState("");

  const submit = (): void => {
    const key = newRuleKey.trim();
    if (!KEYPAD_RE.test(key)) {
      setError(t("dispatchRules.list.ruleKeyInvalid"));
      return;
    }
    setError("");
    copy.mutate(
      { id: rule.id, newRuleKey: key },
      {
        onSuccess: (created) => {
          onClose();
          toast(t("dispatchRules.detail.copyOk", { ruleKey: created.ruleKey }), "success");
        },
        onError: (err) => {
          setError(errText(err));
        },
      },
    );
  };

  return (
    <Dialog
      open
      title={t("dispatchRules.detail.copyTitle")}
      hint={`${rule.ruleKey} · v${rule.version}`}
      width={440}
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      footer={
        <div {...stylex.props(styles.actions)}>
          <Button variant="secondary" onClick={onClose}>
            {t("dispatchRules.common.cancel")}
          </Button>
          <Button variant="primary" disabled={copy.isPending} onClick={submit}>
            {t("dispatchRules.common.confirm")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.formCol)}>
        <div>
          <label {...stylex.props(styles.fieldLabel)}>
            {t("dispatchRules.detail.copyKeyLabel")}
          </label>
          <Input
            value={newRuleKey}
            onChange={setNewRuleKey}
            ariaLabel={t("dispatchRules.detail.copyKeyLabel")}
            mono
          />
        </div>
        {error !== "" && (
          <div role="alert" {...stylex.props(styles.fieldError)}>
            {error}
          </div>
        )}
      </div>
    </Dialog>
  );
}
