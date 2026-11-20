import { ApiError } from "@kortex/api-client";
import { Button, Dialog, FieldHint, Input, Select, Switch, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useForm } from "@tanstack/react-form";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, useEscalationMutations } from "./api";
import type { EscalationPolicyUpsert, TargetType, TriggerType } from "./api-types";

// 升级链新建弹框（TanStack Form）。创建载荷 tiers 必填（minItems 1——42278 档位校验）
// → 弹框内附首档默认行（创建后在编辑器精修档位）；escalationKey 创建后不可改。
// 键冲突 40954 回显弹框内。档位编辑器 = /admin/sla/escalations/$escalationKey 深链。

const KEY_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  row: { alignItems: "center", display: "flex", gap: 8 },
  rowLabel: { fontSize: 12.5, width: 96 },
  switchRow: { alignItems: "center", display: "flex", gap: 8 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "6px 8px",
  },
});

const TRIGGER_TYPES: TriggerType[] = ["TTO_BREACH", "TTR_BREACH", "TASK_DWELL", "DOC_DWELL"];
const TARGET_TYPES: TargetType[] = [
  "ROLE",
  "ORG",
  "SUPERVISOR",
  "REGION_DISPATCH_CENTER",
  "COMPANY_DISPATCH_CENTER",
];

function triggerLabel(trigger: TriggerType): string {
  return `sla.editor.trigger${trigger}`;
}

export function EscalationFormDialog(props: { onClose: () => void }) {
  const { t } = useTranslation();
  const { create } = useEscalationMutations();
  const [error, setError] = useState("");

  const form = useForm({
    defaultValues: {
      escalationKey: "",
      name: "",
      enabled: true,
      minGapMinutes: "",
      repeatIntervalMinutes: "",
      description: "",
      // 首档默认行（tiers minItems 1——创建后编辑器精修）
      tierTrigger: "TTO_BREACH" as TriggerType,
      tierThreshold: "",
      tierAction: "REMIND",
      tierTargetType: "REGION_DISPATCH_CENTER" as TargetType,
      tierTargetRef: "",
      tierTargetLevel: "",
    },
    onSubmit: async ({ value }) => {
      setError("");
      if (!KEY_RE.test(value.escalationKey.trim())) {
        setError(t("sla.policies.slaKeyInvalid"));
        return;
      }
      if (value.tierTrigger === "TASK_DWELL" || value.tierTrigger === "DOC_DWELL") {
        if (value.tierThreshold.trim() === "") {
          setError(t("sla.editor.thresholdRequired"));
          return;
        }
      }
      if (value.tierTargetType === "ROLE" || value.tierTargetType === "ORG") {
        if (value.tierTargetRef.trim() === "") {
          setError(t("sla.editor.targetRefRequired"));
          return;
        }
      }
      const tier: EscalationPolicyUpsert["tiers"][number] = {
        triggerType: value.tierTrigger,
        action: value.tierAction.trim(),
        target:
          value.tierTargetType === "SUPERVISOR"
            ? {
                type: "SUPERVISOR",
                level: Math.max(1, Number(value.tierTargetLevel.trim() || "1")),
                relativeTo: "INITIATOR",
              }
            : value.tierTargetType === "ROLE" || value.tierTargetType === "ORG"
              ? { type: value.tierTargetType, ref: value.tierTargetRef.trim() }
              : { type: value.tierTargetType },
      };
      if (value.tierTrigger === "TASK_DWELL" || value.tierTrigger === "DOC_DWELL") {
        tier.threshold = value.tierThreshold.trim();
      }
      const body: EscalationPolicyUpsert = {
        escalationKey: value.escalationKey.trim(),
        name: value.name.trim(),
        enabled: value.enabled,
        tiers: [tier],
        minGapMinutes: value.minGapMinutes.trim() === "" ? null : Number(value.minGapMinutes),
        repeatIntervalMinutes:
          value.repeatIntervalMinutes.trim() === "" ? null : Number(value.repeatIntervalMinutes),
        description: value.description.trim() === "" ? null : value.description.trim(),
      };
      try {
        await create.mutateAsync(body);
        toast(t("sla.escalations.created"), "success");
        props.onClose();
      } catch (e) {
        if (e instanceof ApiError && e.code === 40954) setError(t("sla.escalations.keyConflict"));
        else setError(errText(e));
      }
    },
  });

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t("sla.escalations.createTitle")}
      width={560}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("sla.common.cancel")}
          </Button>
          <Button
            variant="primary"
            disabled={create.isPending}
            onClick={() => void form.handleSubmit()}
          >
            {t("sla.common.create")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.escalations.escalationKey")}</span>
        <form.Field name="escalationKey">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              mono
              placeholder="wo-critical-escalation"
              ariaLabel={t("sla.escalations.escalationKey")}
            />
          )}
        </form.Field>
        <FieldHint>{t("sla.escalations.escalationKeyHint")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.nameCol")}</span>
        <form.Field name="name">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              ariaLabel={t("sla.policies.nameCol")}
            />
          )}
        </form.Field>
      </div>
      <div {...stylex.props(styles.switchRow)}>
        <span {...stylex.props(styles.rowLabel)}>{t("sla.escalations.enabledLabel")}</span>
        <form.Field name="enabled">
          {(field) => (
            <Switch
              checked={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              ariaLabel={t("sla.escalations.enabledLabel")}
            />
          )}
        </form.Field>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.escalations.minGap")}</span>
        <form.Field name="minGapMinutes">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              mono
              ariaLabel={t("sla.escalations.minGap")}
            />
          )}
        </form.Field>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.escalations.repeatInterval")}</span>
        <form.Field name="repeatIntervalMinutes">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              mono
              ariaLabel={t("sla.escalations.repeatInterval")}
            />
          )}
        </form.Field>
      </div>
      {/* 首档默认行（创建最小档——精修走编辑器深链） */}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.editor.triggerType")}</span>
        <form.Field name="tierTrigger">
          {(field) => (
            <Select
              value={field.state.value}
              onChange={(next) => void field.handleChange(next as TriggerType)}
              options={TRIGGER_TYPES.map((trigger) => ({
                value: trigger,
                label: t(triggerLabel(trigger)),
              }))}
              ariaLabel={t("sla.editor.triggerType")}
            />
          )}
        </form.Field>
        <form.Subscribe selector={(state) => state.values.tierTrigger}>
          {(trigger) =>
            trigger === "TASK_DWELL" || trigger === "DOC_DWELL" ? (
              <form.Field name="tierThreshold">
                {(field) => (
                  <Input
                    value={field.state.value}
                    onChange={(next) => void field.handleChange(next)}
                    mono
                    placeholder="PT30M"
                    ariaLabel={t("sla.editor.threshold")}
                  />
                )}
              </form.Field>
            ) : null
          }
        </form.Subscribe>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.editor.action")}</span>
        <form.Field name="tierAction">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              mono
              ariaLabel={t("sla.editor.action")}
            />
          )}
        </form.Field>
        <FieldHint>{t("sla.editor.actionHint")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.editor.target")}</span>
        <form.Field name="tierTargetType">
          {(field) => (
            <Select
              value={field.state.value}
              onChange={(next) => void field.handleChange(next as TargetType)}
              options={TARGET_TYPES.map((target) => ({
                value: target,
                label: t(`sla.editor.target${target}`),
              }))}
              ariaLabel={t("sla.editor.target")}
            />
          )}
        </form.Field>
        <form.Subscribe selector={(state) => state.values.tierTargetType}>
          {(targetType) =>
            targetType === "ROLE" || targetType === "ORG" ? (
              <form.Field name="tierTargetRef">
                {(field) => (
                  <Input
                    value={field.state.value}
                    onChange={(next) => void field.handleChange(next)}
                    mono
                    ariaLabel={t("sla.editor.targetRef")}
                  />
                )}
              </form.Field>
            ) : targetType === "SUPERVISOR" ? (
              <form.Field name="tierTargetLevel">
                {(field) => (
                  <Input
                    value={field.state.value}
                    onChange={(next) => void field.handleChange(next)}
                    mono
                    placeholder="1"
                    ariaLabel={t("sla.editor.targetLevel")}
                  />
                )}
              </form.Field>
            ) : null
          }
        </form.Subscribe>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.escalations.descLabel")}</span>
        <form.Field name="description">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              ariaLabel={t("sla.escalations.descLabel")}
            />
          )}
        </form.Field>
      </div>
      {error !== "" && (
        <div {...stylex.props(styles.error)} role="alert">
          {error}
        </div>
      )}
      <div {...stylex.props(styles.note)}>{t("sla.escalations.initialTierNote")}</div>
    </Dialog>
  );
}
