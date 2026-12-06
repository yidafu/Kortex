import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Empty, PageHeader, RouteTabs } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useSlaPolicies } from "./api";
import type { SlaPolicy } from "./api-types";
import { adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// SLA 策略详情 scaffold（/admin/sla/policies/$slaKey 与 /ttr /escalation 三页签共用——
// 模板 B：PageHeader（名称 + slaKey mono badge + 状态 Tag + 返回）+ RouteTabs
// （概览 = 当前路径，TTO·TTR / 升级链 = 子路由）。取数复用 useSlaPolicies 缓存。

const TAB_DEFS = [
  { key: "overview", labelKey: "admin.common.tabOverview", suffix: "" },
  { key: "ttr", labelKey: "page.admin.slaPolicyTtr", suffix: "/ttr" },
  { key: "escalation", labelKey: "page.admin.slaPolicyEscalation", suffix: "/escalation" },
] as const;

export type SlaPolicyTabKey = (typeof TAB_DEFS)[number]["key"];

export function SlaPolicyScaffold(props: {
  activeKey: SlaPolicyTabKey;
  actions?: ReactNode;
  children: ReactNode;
}) {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as { slaKey?: string };
  const slaKey = params.slaKey ?? "";
  const policiesQuery = useSlaPolicies();
  const policy: SlaPolicy | null =
    (policiesQuery.data ?? []).find((entry) => entry.slaKey === slaKey) ?? null;

  const back = () => void navigate({ to: "/admin/sla/policies" });

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={policy?.name ?? t("page.admin.slaPolicyDetail")}
        badge={slaKey !== "" ? slaKey : undefined}
        status={
          policy !== null
            ? {
                label: t(policy.enabled ? "sla.common.enabled" : "sla.common.disabled"),
                tone: policy.enabled ? "success" : "muted",
                dot: true,
              }
            : undefined
        }
        backLabel={t("admin.sla.policyBack")}
        onBack={back}
        actions={props.actions}
      />
      <RouteTabs
        ariaLabel={t("page.admin.slaPolicyDetail")}
        activeKey={props.activeKey}
        onNavigate={(to) => void navigate({ to })}
        tabs={TAB_DEFS.map((def) => ({
          key: def.key,
          label: t(def.labelKey),
          to:
            def.suffix === ""
              ? `/admin/sla/policies/${slaKey}`
              : `/admin/sla/policies/${slaKey}${def.suffix}`,
        }))}
      />
      <div {...stylex.props(adminStyles.content)}>
        {policiesQuery.isPending ? (
          <span {...stylex.props(adminStyles.muted)}>{t("sla.common.loading")}</span>
        ) : policy === null ? (
          <Empty
            text={t("admin.common.notFound")}
            action={
              <Button size="sm" variant="secondary" onClick={back}>
                {t("admin.sla.policyBack")}
              </Button>
            }
          />
        ) : (
          props.children
        )}
      </div>
    </div>
  );
}
