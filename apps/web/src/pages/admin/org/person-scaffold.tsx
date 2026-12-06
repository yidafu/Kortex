import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Empty, PageHeader, RouteTabs } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { usePersonDetail } from "./api";
import { adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 人员详情 scaffold（/admin/org/people/$personId 与 orgs/roles/skills/workload 四页签共用
// ——模板 B：PageHeader（姓名 + 状态 Tag + KeyCap 工号 badge）+ RouteTabs（概览 = 当前路径，
// 页签 = 子路由，切页签改 URL）。取数复用 usePersonDetail 缓存（页签间同 queryKey 去重）。
// 状态动作（编辑/请假/销假/离职）与编辑弹框由概览页签承载（actions 由 PersonDetailPage 注入）。

const TAB_DEFS = [
  { key: "overview", labelKey: "admin.common.tabOverview", suffix: "" },
  { key: "orgs", labelKey: "org.personDetail.facetOrgs", suffix: "/orgs" },
  { key: "roles", labelKey: "org.personDetail.facetRoles", suffix: "/roles" },
  { key: "skills", labelKey: "org.personDetail.facetSkills", suffix: "/skills" },
  { key: "workload", labelKey: "org.personDetail.facetWorkload", suffix: "/workload" },
] as const;

export type PersonTabKey = (typeof TAB_DEFS)[number]["key"];

export function PersonDetailScaffold(props: {
  activeKey: PersonTabKey;
  actions?: ReactNode;
  children: ReactNode;
}) {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as { personId?: string };
  const id = Number(params.personId);
  const detail = usePersonDetail(Number.isNaN(id) ? null : id);
  const person = detail.data?.person ?? null;

  const back = () => void navigate({ to: "/admin/org/people" });

  function statusTone(status: "ACTIVE" | "LEAVE" | "RESIGNED"): "success" | "warning" | "muted" {
    if (status === "ACTIVE") return "success";
    if (status === "LEAVE") return "warning";
    return "muted";
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={person?.name ?? t("page.admin.personDetail")}
        status={
          person !== null
            ? {
                label: t(`org.people.status${person.status}`),
                tone: statusTone(person.status),
                dot: true,
              }
            : undefined
        }
        badge={person?.employeeNo ?? person?.username ?? undefined}
        backLabel={t("admin.org.personBack")}
        onBack={back}
        actions={props.actions}
      />
      <RouteTabs
        ariaLabel={t("page.admin.personDetail")}
        activeKey={props.activeKey}
        onNavigate={(to) => void navigate({ to })}
        tabs={TAB_DEFS.map((def) => ({
          key: def.key,
          label: t(def.labelKey),
          to:
            def.suffix === ""
              ? `/admin/org/people/${params.personId}`
              : `/admin/org/people/${params.personId}${def.suffix}`,
        }))}
      />
      <div {...stylex.props(adminStyles.content)}>
        {detail.isPending ? (
          <span {...stylex.props(adminStyles.muted)}>{t("org.common.loading")}</span>
        ) : person === null ? (
          <Empty
            text={t("org.personDetail.notFound")}
            action={
              <Button size="sm" variant="secondary" onClick={back}>
                {t("org.personDetail.backToList")}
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
