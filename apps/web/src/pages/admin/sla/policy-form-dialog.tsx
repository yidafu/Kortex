import { ApiError } from "@kortex/api-client";
import { Button, Dialog, FieldHint, Input, Select, Switch, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useForm } from "@tanstack/react-form";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, useEscalations, useSlaPolicyMutations } from "./api";
import type { SlaPolicy, SlaPolicyUpsert, TtoBreachAction } from "./api-types";

// SLA 策略新建/编辑弹框（TanStack Form——表单状态机唯一选型，AGENTS 规则 8）。
// slaKey 创建后不可改（编辑态禁输）；TTO 值域 DURATION/AT（拒 ABSOLUTE——后端 SlaSpecValidator
// 分侧值域前端同口径预检）；TTR 值域 ABSOLUTE/DURATION（拒 AT）；pause.suspended 恒 true
// （false 资产毒化 422 拒——前端不出开关只出注记）。40993 键冲突 / 40994 版本冲突回显弹框内。
// 升级链下拉数据源 = GET /escalation-policies 管理页资产清单（含停用标注）。

const KEY_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
const AT_RE = /^\d{2}:\d{2}$/;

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

const BREACH_ACTIONS: TtoBreachAction[] = [
  "REMIND",
  "ESCALATION",
  "AUTO_ASSIGN",
  "RECALL_REDISPATCH",
];

export function PolicyFormDialog(props: { existing: SlaPolicy | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { create, update } = useSlaPolicyMutations();
  const escalations = useEscalations();
  const existing = props.existing;
  const isEdit = existing !== null;
  const [error, setError] = useState("");

  const form = useForm({
    defaultValues: {
      slaKey: existing?.slaKey ?? "",
      name: existing?.name ?? "",
      enabled: existing?.enabled ?? true,
      ttoType: (existing?.tto.type === "AT" ? "AT" : "DURATION") as "DURATION" | "AT",
      ttoDuration: existing?.tto.duration ?? "",
      ttoAt: existing?.tto.at ?? "",
      ttrType: (existing?.ttr.type === "DURATION" ? "DURATION" : "ABSOLUTE") as
        | "DURATION"
        | "ABSOLUTE",
      ttrDuration: existing?.ttr.duration ?? "",
      calendarKey: existing?.calendarKey ?? "",
      pauseDelegate: existing?.pause.delegate ?? false,
      pauseWaiting: existing?.pause.waiting ?? false,
      ttoBreachAction: (existing?.ttoBreachAction ?? "REMIND") as TtoBreachAction,
      escalationKey: existing?.escalationKey ?? "",
      description: existing?.description ?? "",
    },
    onSubmit: async ({ value }) => {
      setError("");
      if (!isEdit && !KEY_RE.test(value.slaKey.trim())) {
        setError(t("sla.policies.slaKeyInvalid"));
        return;
      }
      if (value.ttoType === "DURATION" && value.ttoDuration.trim() === "") {
        setError(t("sla.policies.clockDurationRequired"));
        return;
      }
      if (value.ttoType === "AT" && !AT_RE.test(value.ttoAt.trim())) {
        setError(t("sla.policies.clockAtRequired"));
        return;
      }
      if (value.ttrType === "DURATION" && value.ttrDuration.trim() === "") {
        setError(t("sla.policies.clockDurationRequired"));
        return;
      }
      const tto: SlaPolicyUpsert["tto"] =
        value.ttoType === "DURATION"
          ? { type: "DURATION", duration: value.ttoDuration.trim() }
          : { type: "AT", at: value.ttoAt.trim() };
      const ttr: SlaPolicyUpsert["ttr"] =
        value.ttrType === "DURATION"
          ? { type: "DURATION", duration: value.ttrDuration.trim() }
          : { type: "ABSOLUTE" };
      const body: SlaPolicyUpsert = {
        slaKey: value.slaKey.trim(),
        name: value.name.trim(),
        enabled: value.enabled,
        tto,
        ttr,
        calendarKey: value.calendarKey.trim() === "" ? null : value.calendarKey.trim(),
        pause: { suspended: true, delegate: value.pauseDelegate, waiting: value.pauseWaiting },
        ttoBreachAction: value.ttoBreachAction,
        escalationKey: value.escalationKey === "" ? null : value.escalationKey,
        description: value.description.trim() === "" ? null : value.description.trim(),
      };
      if (isEdit) body.version = existing.versionNo;
      try {
        if (isEdit) {
          await update.mutateAsync({ slaKey: existing.slaKey, body });
          toast(t("sla.policies.saved"), "success");
        } else {
          await create.mutateAsync(body);
          toast(t("sla.policies.created"), "success");
        }
        props.onClose();
      } catch (e) {
        if (e instanceof ApiError && e.code === 40993) setError(t("sla.policies.keyConflict"));
        else if (e instanceof ApiError && e.code === 40994)
          setError(t("sla.policies.versionConflict"));
        else setError(errText(e));
      }
    },
  });

  const escalationOptions = (escalations.data ?? []).map((entry) => ({
    value: entry.escalationKey,
    label: `${entry.name}（${entry.escalationKey}）${entry.enabled ? "" : " · 停用"}`,
  }));

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={
        isEdit
          ? t("sla.policies.editTitle", { slaKey: existing.slaKey })
          : t("sla.policies.createTitle")
      }
      width={560}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("sla.common.cancel")}
          </Button>
          <Button
            variant="primary"
            disabled={create.isPending || update.isPending}
            onClick={() => void form.handleSubmit()}
          >
            {isEdit ? t("sla.common.save") : t("sla.common.create")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.slaKey")}</span>
        <form.Field name="slaKey">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              disabled={isEdit}
              mono
              placeholder="alert-response"
              ariaLabel={t("sla.policies.slaKey")}
            />
          )}
        </form.Field>
        <FieldHint tone={isEdit ? "danger" : "muted"}>{t("sla.policies.slaKeyHint")}</FieldHint>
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
        <span {...stylex.props(styles.rowLabel)}>{t("sla.policies.enabledLabel")}</span>
        <form.Field name="enabled">
          {(field) => (
            <Switch
              checked={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              ariaLabel={t("sla.policies.enabledLabel")}
            />
          )}
        </form.Field>
      </div>
      {/* TTO 口径（值域 DURATION/AT） */}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.tto")}</span>
        <div {...stylex.props(styles.row)}>
          <form.Field name="ttoType">
            {(field) => (
              <Select
                value={field.state.value}
                onChange={(next) => void field.handleChange(next as "DURATION" | "AT")}
                options={[
                  { value: "DURATION", label: t("sla.policies.clockDURATION") },
                  { value: "AT", label: t("sla.policies.clockAT") },
                ]}
                ariaLabel={`${t("sla.policies.tto")} ${t("sla.policies.clockType")}`}
              />
            )}
          </form.Field>
          <form.Subscribe selector={(state) => state.values.ttoType}>
            {(ttoType) =>
              ttoType === "DURATION" ? (
                <form.Field name="ttoDuration">
                  {(field) => (
                    <Input
                      value={field.state.value}
                      onChange={(next) => void field.handleChange(next)}
                      mono
                      placeholder="PT2H"
                      ariaLabel={t("sla.policies.clockDuration")}
                    />
                  )}
                </form.Field>
              ) : (
                <form.Field name="ttoAt">
                  {(field) => (
                    <Input
                      value={field.state.value}
                      onChange={(next) => void field.handleChange(next)}
                      mono
                      placeholder="09:00"
                      ariaLabel={t("sla.policies.clockAt")}
                    />
                  )}
                </form.Field>
              )
            }
          </form.Subscribe>
        </div>
      </div>
      {/* TTR 口径（值域 ABSOLUTE/DURATION） */}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.ttr")}</span>
        <div {...stylex.props(styles.row)}>
          <form.Field name="ttrType">
            {(field) => (
              <Select
                value={field.state.value}
                onChange={(next) => void field.handleChange(next as "DURATION" | "ABSOLUTE")}
                options={[
                  { value: "ABSOLUTE", label: t("sla.policies.clockABSOLUTE") },
                  { value: "DURATION", label: t("sla.policies.clockDURATION") },
                ]}
                ariaLabel={`${t("sla.policies.ttr")} ${t("sla.policies.clockType")}`}
              />
            )}
          </form.Field>
          <form.Subscribe selector={(state) => state.values.ttrType}>
            {(ttrType) =>
              ttrType === "DURATION" ? (
                <form.Field name="ttrDuration">
                  {(field) => (
                    <Input
                      value={field.state.value}
                      onChange={(next) => void field.handleChange(next)}
                      mono
                      placeholder="PT4H"
                      ariaLabel={`${t("sla.policies.ttr")} ${t("sla.policies.clockDuration")}`}
                    />
                  )}
                </form.Field>
              ) : null
            }
          </form.Subscribe>
        </div>
        <FieldHint>{t("sla.policies.ttoDomainNote")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.calendarKey")}</span>
        <form.Field name="calendarKey">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              mono
              ariaLabel={t("sla.policies.calendarKey")}
            />
          )}
        </form.Field>
        <FieldHint>{t("sla.policies.calendarNone")}</FieldHint>
      </div>
      {/* 暂停规则（suspended 恒 true 不出开关） */}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.pause")}</span>
        <div {...stylex.props(styles.switchRow)}>
          <span {...stylex.props(styles.rowLabel)}>{t("sla.policies.pauseDelegate")}</span>
          <form.Field name="pauseDelegate">
            {(field) => (
              <Switch
                checked={field.state.value}
                onChange={(next) => void field.handleChange(next)}
                ariaLabel={t("sla.policies.pauseDelegate")}
              />
            )}
          </form.Field>
        </div>
        <div {...stylex.props(styles.switchRow)}>
          <span {...stylex.props(styles.rowLabel)}>{t("sla.policies.pauseWaiting")}</span>
          <form.Field name="pauseWaiting">
            {(field) => (
              <Switch
                checked={field.state.value}
                onChange={(next) => void field.handleChange(next)}
                ariaLabel={t("sla.policies.pauseWaiting")}
              />
            )}
          </form.Field>
        </div>
        <FieldHint>{t("sla.policies.pauseNote")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.breachAction")}</span>
        <form.Field name="ttoBreachAction">
          {(field) => (
            <Select
              value={field.state.value}
              onChange={(next) => void field.handleChange(next as TtoBreachAction)}
              options={BREACH_ACTIONS.map((action) => ({
                value: action,
                label: t(`sla.policies.breach${action}`),
              }))}
              ariaLabel={t("sla.policies.breachAction")}
            />
          )}
        </form.Field>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.escalationKey")}</span>
        <form.Field name="escalationKey">
          {(field) => (
            <Select
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              placeholder={t("sla.policies.escalationNone")}
              options={escalationOptions}
              ariaLabel={t("sla.policies.escalationKey")}
            />
          )}
        </form.Field>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("sla.policies.descLabel")}</span>
        <form.Field name="description">
          {(field) => (
            <Input
              value={field.state.value}
              onChange={(next) => void field.handleChange(next)}
              ariaLabel={t("sla.policies.descLabel")}
            />
          )}
        </form.Field>
      </div>
      {error !== "" && (
        <div {...stylex.props(styles.error)} role="alert">
          {error}
        </div>
      )}
      <div {...stylex.props(styles.note)}>{t("sla.policies.ttoDomainNote")}</div>
    </Dialog>
  );
}
