import { useParams } from "@tanstack/react-router";
import { Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { usePersonDetail } from "./api";
import { PersonDetailScaffold } from "./person-scaffold";
import { AdminCard, adminStyles } from "../kit";

// 人员详情·技能页签（/admin/org/people/$personId/skills——详情聚合 skills
// （画像 skill-keys + 等级）。

export function PersonSkillsTab() {
  const params = useParams({ strict: false }) as { personId?: string };
  const personId = params.personId ?? "";
  const { t } = useTranslation();
  const id = Number(personId);
  const detail = usePersonDetail(Number.isNaN(id) ? null : id);
  const skills = detail.data?.skills ?? [];

  return (
    <PersonDetailScaffold activeKey="skills">
      <AdminCard ariaLabel={t("org.personDetail.facetSkills")}>
        {skills.length === 0 ? (
          <span {...stylex.props(adminStyles.muted)}>{t("org.personDetail.noSkills")}</span>
        ) : (
          <div style={{ alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 }}>
            {skills.map((skill) => (
              <Tag key={skill.skillKey} tone="violet">
                {skill.skillKey} ·{" "}
                {t("org.personDetail.skillLevel", { level: String(skill.level) })}
              </Tag>
            ))}
          </div>
        )}
      </AdminCard>
    </PersonDetailScaffold>
  );
}
