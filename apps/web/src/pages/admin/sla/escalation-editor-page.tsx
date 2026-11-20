import { ApiError, createKortexClient } from "@kortex/api-client";
import { Button, Empty, FieldHint, Input, Select, Switch, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useForm } from "@tanstack/react-form";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useState } from "react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { errText, useEscalationMutations } from "./api";
import type {
  EscalationPolicy,
  EscalationPolicyUpsert,
  EscalationTier,
  SlaPaths,
  TargetRelativeTo,
  TargetType,
  TriggerType,
} from "./api-types";

// 升级链编辑器页（/admin/sla/escalations/$escalationKey——≤20 档：档位行增删/排序/字段编辑
// + 档数上限前端拦截〔20 档即拦，后端 42278 兜底〕+ 保存 CAS〔PUT version——冲突 40955 回显〕）。
// TanStack Form tiers 数组行编辑（pushValue/removeValue/setValue——create-table-form columns 先例）。

const client = createKortexClient<SlaPaths>("/api");

const MAX_TIERS = 20;

const TRIGGER_TYPES: TriggerType[] = ["TTO_BREACH", "TTR_BREACH", "TASK_DWELL", "DOC_DWELL"];
const TARGET_TYPES: TargetType[] = [
  "ROLE",
  "ORG",
  "SUPERVISOR",
  "REGION_DISPATCH_CENTER",
  "COMPANY_DISPATCH_CENTER",
];
const RELATIVE_TO: TargetRelativeTo[] = ["INITIATOR", "CURRENT_HANDLER"];

interface TierFormValue {
  triggerType: TriggerType;
  threshold: string;
  action: string;
  /** k=v 逗号分隔文本（actionParams 平铺字符串键值——编辑态展平） */
  actionParamsText: string;
  targetType: TargetType;
  targetRef: string;
  targetLevel: string;
  relativeTo: TargetRelativeTo;
  repeatIntervalMinutes: string;
}

function tierToFormValue(tier: EscalationTier): TierFormValue {
  return {
    triggerType: tier.triggerType,
    threshold: tier.threshold ?? "",
    action: tier.action,
    actionParamsText: Object.entries(tier.actionParams ?? {})
      .map(([key, value]) => `${key}=${value}`)
      .join(","),
    targetType: tier.target.type,
    targetRef: tier.target.ref ?? "",
    targetLevel:
      tier.target.level === null || tier.target.level === undefined
        ? ""
        : String(tier.target.level),
    relativeTo: tier.target.relativeTo ?? "INITIATOR",
    repeatIntervalMinutes:
      tier.repeatIntervalMinutes === null || tier.repeatIntervalMinutes === undefined
        ? ""
        : String(tier.repeatIntervalMinutes),
  };
}

function emptyTierValue(): TierFormValue {
  return {
    triggerType: "TTO_BREACH",
    threshold: "",
    action: "REMIND",
    actionParamsText: "",
    targetType: "REGION_DISPATCH_CENTER",
    targetRef: "",
    targetLevel: "",
    relativeTo: "INITIATOR",
    repeatIntervalMinutes: "",
  };
}

/** "k=v" 逗号分隔文本 → 平铺键值（无等号片段跳过——后端 422 兜底） */
function parseActionParams(text: string): { [key: string]: string } {
  const out: { [key: string]: string } = {};
  for (const pair of text.split(",")) {
    const idx = pair.indexOf("=");
    if (idx <= 0) continue;
    const key = pair.slice(0, idx).trim();
    const value = pair.slice(idx + 1).trim();
    if (key !== "") out[key] = value;
  }
  return out;
}

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", flex: 1, minWidth: 0 },
  crumbbar: { alignItems: "center", display: "flex", gap: 10, padding: "8px 24px 0" },
  crumb: { color: "var(--kx-fg-muted)", fontSize: 12 },
  crumbCurrent: { color: "var(--kx-fg)", fontWeight: 500 },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    gap: 12,
    minHeight: 0,
    overflowY: "auto",
    padding: "12px 24px 16px",
  },
  inner: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    maxWidth: 1160,
    margin: "0 auto",
    width: "100%",
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    padding: 12,
  },
  sectionTitle: { fontSize: 13, fontWeight: 600, marginBottom: 8 },
  field: { display: "flex", flexDirection: "column", gap: 4, marginBottom: 8 },
  label: { fontSize: 13, fontWeight: 500 },
  row: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  rowLabel: { fontSize: 12.5, width: 96 },
  switchRow: { alignItems: "center", display: "flex", gap: 8, marginBottom: 8 },
  tierCard: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    marginBottom: 10,
    padding: 8,
  },
  tierHead: { alignItems: "center", display: "flex", gap: 8, marginBottom: 6 },
  tierBadge: {
    backgroundColor: "var(--kx-primary-soft)",
    borderRadius: 6,
    color: "var(--kx-primary)",
    fontSize: 12,
    fontWeight: 600,
    padding: "1px 8px",
  },
  tierOps: { display: "flex", flexWrap: "wrap", gap: 4, marginLeft: "auto" },
  fieldCol: { display: "flex", flex: 1, flexDirection: "column", gap: 4, minWidth: 160 },
  fieldSmallLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end", marginTop: 8 },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
  back: { alignSelf: "flex-start" },
});

function crumbbar(t: (key: string) => string, escalationKey: string): ReactNode {
  return (
    <div {...stylex.props(styles.crumbbar)}>
      <span {...stylex.props(styles.crumb)}>
        管理 / {t("nav.admin.sla")} / {t("sla.escalations.title")} /{" "}
      </span>
      <span {...stylex.props(styles.crumbCurrent)}>{escalationKey}</span>
    </div>
  );
}

export function EscalationEditorPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as { escalationKey?: string };
  const escalationKey = params.escalationKey ?? "";

  const detail = useQuery({
    queryKey: ["sla", "escalation", escalationKey],
    enabled: escalationKey !== "",
    queryFn: async (): Promise<EscalationPolicy> => {
      const { data } = await client.GET("/escalation-policies/{escalationKey}", {
        params: { path: { escalationKey } },
      });
      return data!;
    },
  });

  if (detail.isPending) {
    return (
      <div {...stylex.props(styles.page)}>
        {crumbbar(t, escalationKey)}
        <div {...stylex.props(styles.panel)}>
          <div {...stylex.props(styles.inner)}>
            <span {...stylex.props(styles.crumb)}>{t("sla.common.loading")}</span>
          </div>
        </div>
      </div>
    );
  }
  if (detail.isError || detail.data === undefined) {
    return (
      <div {...stylex.props(styles.page)}>
        {crumbbar(t, escalationKey)}
        <div {...stylex.props(styles.panel)}>
          <div {...stylex.props(styles.inner)}>
            <Button
              size="sm"
              variant="secondary"
              {...stylex.props(styles.back)}
              onClick={() => {
                void navigate({ to: "/admin/sla/escalations" });
              }}
            >
              {t("sla.editor.backToList")}
            </Button>
            <Empty text={t("sla.editor.notFound")} />
            <span {...stylex.props(styles.crumb)}>{errText(detail.error)}</span>
          </div>
        </div>
      </div>
    );
  }

  return (
    <EscalationEditorForm
      policy={detail.data}
      onBack={() => {
        void navigate({ to: "/admin/sla/escalations" });
      }}
    />
  );
}

function EscalationEditorForm(props: { policy: EscalationPolicy; onBack: () => void }): ReactNode {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const { update } = useEscalationMutations();
  const [error, setError] = useState("");
  const policy = props.policy;

  const form = useForm({
    defaultValues: {
      name: policy.name,
      enabled: policy.enabled,
      minGapMinutes:
        policy.minGapMinutes === null || policy.minGapMinutes === undefined
          ? ""
          : String(policy.minGapMinutes),
      repeatIntervalMinutes:
        policy.repeatIntervalMinutes === null || policy.repeatIntervalMinutes === undefined
          ? ""
          : String(policy.repeatIntervalMinutes),
      description: policy.description ?? "",
      tiers: policy.tiers.map(tierToFormValue),
    },
    onSubmit: async ({ value }) => {
      setError("");
      // 前端校验（后端 42278 兜底——档位值域 / Dwell 阈值 / 目标 ref·level / repeat ≥1）
      for (const [index, row] of value.tiers.entries()) {
        if (row.action.trim() === "") {
          setError(`第 ${index + 1} 档：${t("sla.editor.actionRequired")}`);
          return;
        }
        if (row.triggerType === "TASK_DWELL" || row.triggerType === "DOC_DWELL") {
          if (row.threshold.trim() === "") {
            setError(`第 ${index + 1} 档：${t("sla.editor.thresholdRequired")}`);
            return;
          }
        }
        if (row.targetType === "ROLE" || row.targetType === "ORG") {
          if (row.targetRef.trim() === "") {
            setError(`第 ${index + 1} 档：${t("sla.editor.targetRefRequired")}`);
            return;
          }
        }
        if (row.targetType === "SUPERVISOR") {
          const level = Number(row.targetLevel);
          if (!Number.isInteger(level) || level < 1) {
            setError(`第 ${index + 1} 档：${t("sla.editor.targetLevelRequired")}`);
            return;
          }
        }
        if (
          row.repeatIntervalMinutes.trim() !== "" &&
          (!Number.isInteger(Number(row.repeatIntervalMinutes)) ||
            Number(row.repeatIntervalMinutes) < 1)
        ) {
          setError(`第 ${index + 1} 档：${t("sla.editor.repeatIntervalInvalid")}`);
          return;
        }
      }
      const tiers: EscalationTier[] = value.tiers.map((row) => {
        const tier: EscalationTier = {
          triggerType: row.triggerType,
          action: row.action.trim(),
          target:
            row.targetType === "SUPERVISOR"
              ? {
                  type: "SUPERVISOR",
                  level: Number(row.targetLevel),
                  relativeTo: row.relativeTo,
                }
              : row.targetType === "ROLE" || row.targetType === "ORG"
                ? { type: row.targetType, ref: row.targetRef.trim() }
                : { type: row.targetType },
        };
        if (row.triggerType === "TASK_DWELL" || row.triggerType === "DOC_DWELL") {
          tier.threshold = row.threshold.trim();
        }
        const paramsText = row.actionParamsText.trim();
        if (paramsText !== "") tier.actionParams = parseActionParams(paramsText);
        if (row.repeatIntervalMinutes.trim() !== "") {
          tier.repeatIntervalMinutes = Number(row.repeatIntervalMinutes);
        }
        return tier;
      });
      const body: EscalationPolicyUpsert = {
        escalationKey: policy.escalationKey,
        name: value.name.trim(),
        enabled: value.enabled,
        tiers,
        minGapMinutes: value.minGapMinutes.trim() === "" ? null : Number(value.minGapMinutes),
        repeatIntervalMinutes:
          value.repeatIntervalMinutes.trim() === "" ? null : Number(value.repeatIntervalMinutes),
        description: value.description.trim() === "" ? null : value.description.trim(),
        version: policy.versionNo,
      };
      try {
        await update.mutateAsync({ escalationKey: policy.escalationKey, body });
        toast(t("sla.editor.saved"), "success");
        void queryClient.invalidateQueries({
          queryKey: ["sla", "escalation", policy.escalationKey],
        });
        void queryClient.invalidateQueries({ queryKey: ["sla", "escalations"] });
      } catch (e) {
        // 40955 乐观锁冲突页内回显（与弹框 catch 同口径——错误码优先，余者 errText 兜底）
        if (e instanceof ApiError && e.code === 40955)
          setError(t("sla.escalations.versionConflict"));
        else setError(errText(e));
      }
    },
  });

  return (
    <div {...stylex.props(styles.page)}>
      {crumbbar(t, policy.escalationKey)}
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <Button
            size="sm"
            variant="secondary"
            {...stylex.props(styles.back)}
            onClick={props.onBack}
          >
            {t("sla.editor.backToList")}
          </Button>
          <div {...stylex.props(styles.block)}>
            <div {...stylex.props(styles.sectionTitle)}>
              {t("sla.editor.title", { escalationKey: policy.escalationKey })}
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
          </div>
          <div {...stylex.props(styles.block)}>
            <div {...stylex.props(styles.sectionTitle)}>{t("sla.editor.tiersTitle")}</div>
            <form.Field name="tiers">
              {(tiersField) => {
                const tierRows = tiersField.state.value;
                const atMax = tierRows.length >= MAX_TIERS;
                const moveTier = (index: number, delta: number): void => {
                  const target = index + delta;
                  if (target < 0 || target >= tierRows.length) return;
                  const next = [...tierRows];
                  const swapped = next[index]!;
                  next[index] = next[target]!;
                  next[target] = swapped;
                  void tiersField.setValue(next);
                };
                return (
                  <div>
                    {tierRows.map((_row, index) => (
                      <form.Field key={index} name={`tiers[${index}]` as const}>
                        {(tierField) => (
                          <div {...stylex.props(styles.tierCard)}>
                            <div {...stylex.props(styles.tierHead)}>
                              <span {...stylex.props(styles.tierBadge)}>
                                {t("sla.editor.tierN", { n: index + 1 })}
                              </span>
                              <div {...stylex.props(styles.tierOps)}>
                                <Button
                                  size="sm"
                                  variant="secondary"
                                  disabled={index === 0}
                                  onClick={() => moveTier(index, -1)}
                                >
                                  {t("sla.editor.moveUp")}
                                </Button>
                                <Button
                                  size="sm"
                                  variant="secondary"
                                  disabled={index === tierRows.length - 1}
                                  onClick={() => moveTier(index, 1)}
                                >
                                  {t("sla.editor.moveDown")}
                                </Button>
                                <Button
                                  size="sm"
                                  variant="secondary"
                                  disabled={tierRows.length <= 1}
                                  onClick={() => void tiersField.removeValue(index)}
                                >
                                  {t("sla.editor.removeTier")}
                                </Button>
                              </div>
                            </div>
                            <div {...stylex.props(styles.row)}>
                              <div {...stylex.props(styles.fieldCol)}>
                                <span {...stylex.props(styles.fieldSmallLabel)}>
                                  {t("sla.editor.triggerType")}
                                </span>
                                <Select
                                  value={tierField.state.value.triggerType}
                                  onChange={(next) => {
                                    void tierField.setValue({
                                      ...tierField.state.value,
                                      triggerType: next as TriggerType,
                                    });
                                  }}
                                  options={TRIGGER_TYPES.map((trigger) => ({
                                    value: trigger,
                                    label: t(`sla.editor.trigger${trigger}`),
                                  }))}
                                  ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.triggerType")}`}
                                  size="sm"
                                />
                              </div>
                              {(tierField.state.value.triggerType === "TASK_DWELL" ||
                                tierField.state.value.triggerType === "DOC_DWELL") && (
                                <div {...stylex.props(styles.fieldCol)}>
                                  <span {...stylex.props(styles.fieldSmallLabel)}>
                                    {t("sla.editor.threshold")}
                                  </span>
                                  <Input
                                    value={tierField.state.value.threshold}
                                    onChange={(next) => {
                                      void tierField.setValue({
                                        ...tierField.state.value,
                                        threshold: next,
                                      });
                                    }}
                                    mono
                                    ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.threshold")}`}
                                  />
                                </div>
                              )}
                              <div {...stylex.props(styles.fieldCol)}>
                                <span {...stylex.props(styles.fieldSmallLabel)}>
                                  {t("sla.editor.action")}
                                </span>
                                <Input
                                  value={tierField.state.value.action}
                                  onChange={(next) => {
                                    void tierField.setValue({
                                      ...tierField.state.value,
                                      action: next,
                                    });
                                  }}
                                  mono
                                  ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.action")}`}
                                />
                              </div>
                              <div {...stylex.props(styles.fieldCol)}>
                                <span {...stylex.props(styles.fieldSmallLabel)}>
                                  {t("sla.editor.actionParams")}
                                </span>
                                <Input
                                  value={tierField.state.value.actionParamsText}
                                  onChange={(next) => {
                                    void tierField.setValue({
                                      ...tierField.state.value,
                                      actionParamsText: next,
                                    });
                                  }}
                                  mono
                                  placeholder="priority=HIGH"
                                  ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.actionParams")}`}
                                />
                              </div>
                              <div {...stylex.props(styles.fieldCol)}>
                                <span {...stylex.props(styles.fieldSmallLabel)}>
                                  {t("sla.editor.target")}
                                </span>
                                <Select
                                  value={tierField.state.value.targetType}
                                  onChange={(next) => {
                                    void tierField.setValue({
                                      ...tierField.state.value,
                                      targetType: next as TargetType,
                                    });
                                  }}
                                  options={TARGET_TYPES.map((target) => ({
                                    value: target,
                                    label: t(`sla.editor.target${target}`),
                                  }))}
                                  ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.target")}`}
                                  size="sm"
                                />
                              </div>
                              {(tierField.state.value.targetType === "ROLE" ||
                                tierField.state.value.targetType === "ORG") && (
                                <div {...stylex.props(styles.fieldCol)}>
                                  <span {...stylex.props(styles.fieldSmallLabel)}>
                                    {t("sla.editor.targetRef")}
                                  </span>
                                  <Input
                                    value={tierField.state.value.targetRef}
                                    onChange={(next) => {
                                      void tierField.setValue({
                                        ...tierField.state.value,
                                        targetRef: next,
                                      });
                                    }}
                                    mono
                                    ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.targetRef")}`}
                                  />
                                </div>
                              )}
                              {tierField.state.value.targetType === "SUPERVISOR" && (
                                <>
                                  <div {...stylex.props(styles.fieldCol)}>
                                    <span {...stylex.props(styles.fieldSmallLabel)}>
                                      {t("sla.editor.targetLevel")}
                                    </span>
                                    <Input
                                      value={tierField.state.value.targetLevel}
                                      onChange={(next) => {
                                        void tierField.setValue({
                                          ...tierField.state.value,
                                          targetLevel: next,
                                        });
                                      }}
                                      mono
                                      ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.targetLevel")}`}
                                    />
                                  </div>
                                  <div {...stylex.props(styles.fieldCol)}>
                                    <span {...stylex.props(styles.fieldSmallLabel)}>
                                      {t("sla.editor.relativeTo")}
                                    </span>
                                    <Select
                                      value={tierField.state.value.relativeTo}
                                      onChange={(next) => {
                                        void tierField.setValue({
                                          ...tierField.state.value,
                                          relativeTo: next as TargetRelativeTo,
                                        });
                                      }}
                                      options={RELATIVE_TO.map((relative) => ({
                                        value: relative,
                                        label: t(`sla.editor.relativeTo${relative}`),
                                      }))}
                                      ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.relativeTo")}`}
                                      size="sm"
                                    />
                                  </div>
                                </>
                              )}
                              <div {...stylex.props(styles.fieldCol)}>
                                <span {...stylex.props(styles.fieldSmallLabel)}>
                                  {t("sla.editor.repeatInterval")}
                                </span>
                                <Input
                                  value={tierField.state.value.repeatIntervalMinutes}
                                  onChange={(next) => {
                                    void tierField.setValue({
                                      ...tierField.state.value,
                                      repeatIntervalMinutes: next,
                                    });
                                  }}
                                  mono
                                  ariaLabel={`${t("sla.editor.tierN", { n: index + 1 })} ${t("sla.editor.repeatInterval")}`}
                                />
                              </div>
                            </div>
                          </div>
                        )}
                      </form.Field>
                    ))}
                    {atMax ? (
                      <FieldHint tone="danger">{t("sla.editor.tierMax")}</FieldHint>
                    ) : (
                      <Button
                        size="sm"
                        variant="secondary"
                        onClick={() => void tiersField.pushValue(emptyTierValue())}
                      >
                        {t("sla.editor.addTier")}
                      </Button>
                    )}
                  </div>
                );
              }}
            </form.Field>
            <div {...stylex.props(styles.note)}>{t("sla.editor.saveNote")}</div>
            {error !== "" && (
              <div {...stylex.props(styles.error)} role="alert">
                {error}
              </div>
            )}
            <div {...stylex.props(styles.footer)}>
              <Button
                variant="primary"
                disabled={update.isPending}
                onClick={() => void form.handleSubmit()}
              >
                {t("sla.common.save")}
              </Button>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
