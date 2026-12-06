import { useParams } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useSlaPolicies } from "./api";
import type { SlaPolicy } from "./api-types";
import { SlaPolicyScaffold } from "./policy-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";

// SLA 策略详情·TTO/TTR 页签（/admin/sla/policies/$slaKey/ttr——口径字段只读呈现：
// TTO 值域 DURATION/AT、TTR 值域 ABSOLUTE/DURATION（拒 AT）+ 暂停规则（挂起恒暂停）。
// 调整走「编辑策略」动作区（概览页签）——本页零编辑钮。

export function SlaPolicyTtrTab() {
  const { t } = useTranslation();
  const params = useParams({ strict: false }) as { slaKey?: string };
  const slaKey = params.slaKey ?? "";
  const policiesQuery = useSlaPolicies();
  const policy = (policiesQuery.data ?? []).find((entry) => entry.slaKey === slaKey) ?? null;

  function clockText(clock: SlaPolicy["tto"]): string {
    if (clock.type === "DURATION") return `DURATION ${clock.duration ?? ""}`;
    if (clock.type === "AT") return `AT ${clock.at ?? ""}`;
    return "ABSOLUTE";
  }

  return (
    <SlaPolicyScaffold activeKey="ttr">
      {policy !== null && (
        <AdminCard ariaLabel={t("page.admin.slaPolicyTtr")}>
          <div {...stylex.props(adminStyles.descGrid)}>
            <DescItem label={t("sla.policies.tto")} mono>
              {clockText(policy.tto)}
            </DescItem>
            <DescItem label={t("sla.policies.ttr")} mono>
              {clockText(policy.ttr)}
            </DescItem>
            <DescItem label={t("sla.policies.pauseDelegate")}>
              {t(policy.pause.delegate ? "org.home.on" : "org.home.off")}
            </DescItem>
            <DescItem label={t("sla.policies.pauseWaiting")}>
              {t(policy.pause.waiting ? "org.home.on" : "org.home.off")}
            </DescItem>
            <DescItem label={t("sla.policies.calendarKey")} mono>
              {policy.calendarKey ?? t("sla.policies.calendarNone")}
            </DescItem>
          </div>
          <div {...stylex.props(adminStyles.note)}>{t("sla.policies.pauseNote")}</div>
          <div {...stylex.props(adminStyles.note)}>{t("admin.sla.ttrReadonly")}</div>
        </AdminCard>
      )}
    </SlaPolicyScaffold>
  );
}
