import { useParams } from "@tanstack/react-router";
import { Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { usePersonDetail } from "./api";
import { PersonDetailScaffold } from "./person-scaffold";
import { AdminCard, adminStyles } from "../kit";

// 人员详情·组织归属页签（/admin/org/people/$personId/orgs——orgRelations × orgs 投影，
// 主属唯一 / 兼职多值）。

export function PersonOrgsTab() {
  const params = useParams({ strict: false }) as { personId?: string };
  const personId = params.personId ?? "";
  const { t } = useTranslation();
  const id = Number(personId);
  const detail = usePersonDetail(Number.isNaN(id) ? null : id);

  const relations = detail.data?.orgRelations ?? [];
  const orgs = detail.data?.orgs ?? [];

  return (
    <PersonDetailScaffold activeKey="orgs">
      <AdminCard ariaLabel={t("org.personDetail.facetOrgs")}>
        {relations.length === 0 ? (
          <span {...stylex.props(adminStyles.muted)}>—</span>
        ) : (
          <div style={{ alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 }}>
            {relations.map((relation) => {
              const org = orgs.find((entry) => entry.id === relation.orgId);
              return (
                <Tag key={relation.id} tone={relation.relType === "PRIMARY" ? "primary" : "violet"}>
                  {org?.name ?? String(relation.orgId)}
                  {relation.relType === "PRIMARY"
                    ? ` · ${t("org.personDetail.primary")}`
                    : ` · ${t("org.personDetail.concurrent")}`}
                </Tag>
              );
            })}
          </div>
        )}
      </AdminCard>
    </PersonDetailScaffold>
  );
}
