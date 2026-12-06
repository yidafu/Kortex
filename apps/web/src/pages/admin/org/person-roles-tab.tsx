import { useParams } from "@tanstack/react-router";
import { Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { usePersonProfile } from "./api";
import { PersonDetailScaffold } from "./person-scaffold";
import { AdminCard, adminStyles } from "../kit";

// 人员详情·角色页签（/admin/org/people/$personId/roles——画像 roleNames，
// /person-profiles 聚合面；键占位回退同构）。

export function PersonRolesTab() {
  const params = useParams({ strict: false }) as { personId?: string };
  const personId = params.personId ?? "";
  const { t } = useTranslation();
  const id = Number(personId);
  const profile = usePersonProfile(Number.isNaN(id) ? null : id);
  const roleNames = profile.data?.roleNames ?? [];

  return (
    <PersonDetailScaffold activeKey="roles">
      <AdminCard ariaLabel={t("org.personDetail.facetRoles")}>
        {roleNames.length === 0 ? (
          <span {...stylex.props(adminStyles.muted)}>{t("org.personDetail.noRoles")}</span>
        ) : (
          <div style={{ alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 }}>
            {roleNames.map((roleName) => (
              <Tag key={roleName} tone="primary">
                {roleName}
              </Tag>
            ))}
          </div>
        )}
      </AdminCard>
    </PersonDetailScaffold>
  );
}
