import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Empty, LinkButton, Table, TBody, Td, Th, THead, Tr } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useEscalations, useSlaPolicies } from "./api";
import { SlaPolicyScaffold } from "./policy-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";

// SLA 策略详情·升级链页签（/admin/sla/policies/$slaKey/escalation——GET /escalation-policies
// 按 escalationKey 关联只读呈现（档位表：触发/动作/目标/阈值/间隔/重复）+ 档位编辑器深链。

const styles = stylex.create({
  tdTop: { verticalAlign: "top" },
});

export function SlaPolicyEscalationTab() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as { slaKey?: string };
  const slaKey = params.slaKey ?? "";
  const policiesQuery = useSlaPolicies();
  const policy = (policiesQuery.data ?? []).find((entry) => entry.slaKey === slaKey) ?? null;

  const escalationsQuery = useEscalations();
  const linked =
    policy?.escalationKey !== null && policy?.escalationKey !== undefined
      ? ((escalationsQuery.data ?? []).find(
          (entry) => entry.escalationKey === policy.escalationKey,
        ) ?? null)
      : null;

  return (
    <SlaPolicyScaffold activeKey="escalation">
      {policy === null ? null : policy.escalationKey === null ||
        policy.escalationKey === undefined ? (
        <Empty text={t("admin.sla.escalationNote")} />
      ) : linked === null ? (
        <Empty
          text={`${policy.escalationKey}: ${t("admin.common.notFound")}`}
          action={
            <Button
              size="sm"
              variant="secondary"
              onClick={() =>
                void navigate({
                  to: "/admin/sla/escalations",
                })
              }
            >
              {t("nav.item.admin.sla.escalations")}
            </Button>
          }
        />
      ) : (
        <AdminCard ariaLabel={t("page.admin.slaPolicyEscalation")}>
          <div {...stylex.props(adminStyles.descGrid)}>
            <DescItem label={t("sla.escalations.colKey")} mono>
              {linked.escalationKey}
            </DescItem>
            <DescItem label={t("sla.policies.colName")}>{linked.name}</DescItem>
            <DescItem label={t("sla.escalations.colTiers")}>{linked.tiers.length}</DescItem>
            <DescItem label={t("sla.escalations.minGap")} mono>
              {linked.minGapMinutes ?? "—"} {t("admin.sla.minGapMinutes")}
            </DescItem>
            <DescItem label={t("sla.escalations.repeatInterval")} mono>
              {linked.repeatIntervalMinutes ?? "—"} {t("admin.sla.minGapMinutes")}
            </DescItem>
            <DescItem label={t("sla.common.statusCol")}>
              {t(linked.enabled ? "sla.common.enabled" : "sla.common.disabled")}
            </DescItem>
          </div>
          <Table style={{ marginTop: 10 }}>
            <THead>
              <Tr>
                <Th>{t("admin.sla.tierCol")}</Th>
                <Th>{t("admin.sla.triggerCol")}</Th>
                <Th>{t("admin.sla.actionCol")}</Th>
                <Th>{t("admin.sla.targetCol")}</Th>
                <Th>{t("sla.editor.threshold")}</Th>
                <Th>{t("sla.editor.repeatInterval")}</Th>
              </Tr>
            </THead>
            <TBody>
              {linked.tiers.map((tier, index) => (
                <Tr key={`${tier.action}-${index}`}>
                  <Td className={stylex.props(styles.tdTop).className}>{index + 1}</Td>
                  <Td className={stylex.props(styles.tdTop).className}>
                    {tier.triggerType === "TTO_BREACH"
                      ? t("sla.editor.triggerTTO_BREACH")
                      : tier.triggerType === "TTR_BREACH"
                        ? t("sla.editor.triggerTTR_BREACH")
                        : tier.triggerType === "TASK_DWELL"
                          ? t("sla.editor.triggerTASK_DWELL")
                          : t("sla.editor.triggerDOC_DWELL")}
                  </Td>
                  <Td className={stylex.props(styles.tdTop).className}>
                    <span {...stylex.props(adminStyles.mono)}>{tier.action}</span>
                  </Td>
                  <Td className={stylex.props(styles.tdTop).className}>
                    <span {...stylex.props(adminStyles.mono)}>
                      {tier.target.type}
                      {tier.target.ref ?? ""}
                      {tier.target.type === "SUPERVISOR" && tier.target.level !== undefined
                        ? `:L${tier.target.level}`
                        : ""}
                    </span>
                  </Td>
                  <Td className={stylex.props(styles.tdTop).className}>
                    {tier.triggerType === "DOC_DWELL" || tier.triggerType === "TASK_DWELL"
                      ? (tier.threshold ?? "—")
                      : "—"}
                  </Td>
                  <Td className={stylex.props(styles.tdTop).className}>
                    {tier.repeatIntervalMinutes ?? "—"}
                  </Td>
                </Tr>
              ))}
            </TBody>
          </Table>
          <div style={{ marginTop: 12 }}>
            <LinkButton
              underline
              mono
              onClick={() =>
                void navigate({
                  to: "/admin/sla/escalations/$escalationKey",
                  params: { escalationKey: linked.escalationKey },
                })
              }
            >
              {t("admin.sla.escalationOpenEditor")} →
            </LinkButton>
          </div>
        </AdminCard>
      )}
    </SlaPolicyScaffold>
  );
}
