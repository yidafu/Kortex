import { useParams } from "@tanstack/react-router";
import { Button, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, slaUpsertOf, useSlaPolicies, useSlaPolicyMutations } from "./api";
import type { SlaPolicy } from "./api-types";
import { SlaPolicyScaffold } from "./policy-scaffold";
import { PolicyFormDialog } from "./policy-form-dialog";
import { AdminCard, DescItem, adminStyles } from "../kit";
import { fmtDateTime } from "../../../lib/fmt";

// SLA 策略详情·概览页签（/admin/sla/policies/$slaKey——模板 B 概览：资产字段网格 +
// 编辑（PolicyFormDialog，CAS 40994 冲突回显）/ 启停动作区；TTO·TTR 与升级链独立子路由
// 页签（policy-ttr-tab / policy-escalation-tab）。

/** 口径摘要（DURATION PT2H / AT 09:00 / ABSOLUTE——与清单列同式） */
function clockText(clock: SlaPolicy["tto"]): string {
  if (clock.type === "DURATION") return `DURATION ${clock.duration ?? ""}`;
  if (clock.type === "AT") return `AT ${clock.at ?? ""}`;
  return "ABSOLUTE";
}

const styles = stylex.create({
  error: { color: "var(--kx-danger)", fontSize: 12, marginBottom: 8 },
});

export function SlaPolicyDetailPage() {
  const { t } = useTranslation();
  const params = useParams({ strict: false }) as { slaKey?: string };
  const slaKey = params.slaKey ?? "";
  const policiesQuery = useSlaPolicies();
  const policy = (policiesQuery.data ?? []).find((entry) => entry.slaKey === slaKey) ?? null;
  const { update } = useSlaPolicyMutations();
  const [dialogOpen, setDialogOpen] = useState(false);
  const [opError, setOpError] = useState("");

  async function toggleStatus(target: SlaPolicy): Promise<void> {
    setOpError("");
    try {
      await update.mutateAsync({
        slaKey: target.slaKey,
        body: slaUpsertOf(target, { enabled: !target.enabled }),
      });
      toast(
        t("sla.policies.statusChanged", {
          action: target.enabled ? t("sla.policies.actionDisable") : t("sla.policies.actionEnable"),
        }),
        "success",
      );
    } catch (e) {
      setOpError(errText(e));
    }
  }

  return (
    <SlaPolicyScaffold
      activeKey="overview"
      actions={
        policy === null ? undefined : (
          <>
            <Button size="sm" variant="primary" onClick={() => setDialogOpen(true)}>
              {t("sla.common.edit")}
            </Button>
            <Button
              size="sm"
              variant="secondary"
              disabled={update.isPending}
              onClick={() => void toggleStatus(policy)}
            >
              {t(policy.enabled ? "sla.common.disable" : "sla.common.enable")}
            </Button>
          </>
        )
      }
    >
      {policy !== null && (
        <>
          {opError !== "" && (
            <div {...stylex.props(styles.error)} role="alert">
              {opError}
            </div>
          )}
          <AdminCard ariaLabel={t("admin.common.tabOverview")}>
            <div {...stylex.props(adminStyles.descGrid)}>
              <DescItem label={t("sla.policies.slaKey")} mono>
                {policy.slaKey}
              </DescItem>
              <DescItem label={t("sla.common.statusCol")}>
                <Tag tone={policy.enabled ? "success" : "muted"} dot>
                  {t(policy.enabled ? "sla.common.enabled" : "sla.common.disabled")}
                </Tag>
              </DescItem>
              <DescItem label={t("sla.policies.colTto")} mono>
                {clockText(policy.tto)}
              </DescItem>
              <DescItem label={t("sla.policies.colTtr")} mono>
                {clockText(policy.ttr)}
              </DescItem>
              <DescItem label={t("sla.policies.breachAction")}>
                {t(`sla.policies.breach${policy.ttoBreachAction}`)}
              </DescItem>
              <DescItem label={t("sla.policies.escalationKey")}>
                {policy.escalationKey ?? t("sla.policies.escalationNone")}
              </DescItem>
              <DescItem label={t("admin.sla.fieldCalendar")} mono>
                {policy.calendarKey ?? t("sla.policies.calendarNone")}
              </DescItem>
              <DescItem label={t("admin.sla.fieldVersion")}>{policy.versionNo}</DescItem>
              <DescItem label={t("admin.sla.fieldUpdated")}>
                {fmtDateTime(policy.updateTime)}
              </DescItem>
            </div>
            {policy.description !== null && policy.description !== undefined && (
              <div {...stylex.props(adminStyles.note)}>{policy.description}</div>
            )}
          </AdminCard>
          {dialogOpen && (
            <PolicyFormDialog existing={policy} onClose={() => setDialogOpen(false)} />
          )}
        </>
      )}
    </SlaPolicyScaffold>
  );
}
