import { useNavigate } from "@tanstack/react-router";
import { Button, Checkbox, FieldHint, Input, PageHeader, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, usePersonMutations, useRolesPage } from "./api";
import type { PersonOrgRelType } from "./api-types";
import { OrgTree } from "./org-tree";
import { AdminCard, adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 新建人员页（/admin/org/people/new——模板 C M=960：基本信息 + 组织归属 + 角色一次录入）。
// 原 person-form 弹框升页：POST /persons → 组织归属选填（PUT /persons/{id}/org-relations，
// ≥1 主属 42201）/ 角色选填（PUT /persons/{id}/roles）→ 成功回人员清单。
// 组织候选 = 懒加载组织树（只读选择）；角色候选 = /roles 首页 200（资产数小全量口径）。

const styles = stylex.create({
  card: { maxWidth: 960 },
  field: { display: "flex", flexDirection: "column", gap: 4, marginBottom: 12 },
  label: { fontSize: 13, fontWeight: 500 },
  grid2: {
    display: "grid",
    gap: "0 16px",
    gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
    "@media (max-width: 1279px)": { gridTemplateColumns: "minmax(0, 1fr)" },
  },
  section: { fontSize: 13, fontWeight: 600, margin: "4px 0 10px" },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end", marginTop: 16 },
  treeBox: {
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    maxHeight: 240,
    overflowY: "auto",
    padding: 6,
  },
  relRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8, marginBottom: 8 },
  roleRow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
  },
});

export function PersonCreatePage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();

  const [username, setUsername] = useState("");
  const [name, setName] = useState("");
  const [employeeNo, setEmployeeNo] = useState("");
  const [mobile, setMobile] = useState("");
  const [email, setEmail] = useState("");
  const [homeRegion, setHomeRegion] = useState("");
  const [serviceRegions, setServiceRegions] = useState("");
  /** 组织归属：主属唯一 + 兼职可多选（orgId → relType）；空 = 暂不设置 */
  const [orgRels, setOrgRels] = useState<Map<number, PersonOrgRelType>>(new Map());
  const [roleIds, setRoleIds] = useState<number[]>([]);
  const [error, setError] = useState("");
  const [submitting, setSubmitting] = useState(false);

  const { create, replaceOrgRelations, replaceRoles } = usePersonMutations();
  const rolesQuery = useRolesPage(1, 200);
  const roles = rolesQuery.data?.items ?? [];

  async function submit(): Promise<void> {
    setError("");
    if (username.trim() === "") {
      setError(t("org.personForm.usernameRequired"));
      return;
    }
    if (name.trim() === "") {
      setError(t("org.personForm.nameRequired"));
      return;
    }
    const regionKeys = serviceRegions
      .split(",")
      .map((key) => key.trim())
      .filter((key) => key !== "");
    setSubmitting(true);
    try {
      const person = await create.mutateAsync({
        username: username.trim(),
        name: name.trim(),
        employeeNo: employeeNo.trim() === "" ? null : employeeNo.trim(),
        mobile: mobile.trim() === "" ? null : mobile.trim(),
        email: email.trim() === "" ? null : email.trim(),
        homeRegionKey: homeRegion.trim() === "" ? null : homeRegion.trim(),
        serviceRegionKeys: regionKeys,
      });
      if (orgRels.size > 0) {
        await replaceOrgRelations.mutateAsync({
          id: person.id,
          body: {
            relations: [...orgRels.entries()].map(([orgId, relType]) => ({ orgId, relType })),
          },
        });
      }
      if (roleIds.length > 0) {
        await replaceRoles.mutateAsync({ id: person.id, body: { roleIds } });
      }
      toast(t("admin.org.personCreated"), "success");
      await navigate({ to: "/admin/org/people" });
    } catch (e) {
      setError(t("admin.org.personCreateFailed", { message: errText(e) }));
    } finally {
      setSubmitting(false);
    }
  }

  function toggleOrg(orgId: number): void {
    setOrgRels((prev) => {
      const next = new Map(prev);
      const current = next.get(orgId);
      if (current === undefined) next.set(orgId, "PRIMARY");
      else if (current === "PRIMARY") next.set(orgId, "CONCURRENT");
      else next.delete(orgId);
      return next;
    });
  }

  function toggleRole(id: number): void {
    setRoleIds((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("page.admin.peopleNew")}
        desc={t("admin.org.personCreateHint")}
        backLabel={t("admin.org.personBack")}
        onBack={() => void navigate({ to: "/admin/org/people" })}
      />
      <div {...stylex.props(adminStyles.content)}>
        <div {...stylex.props(styles.card)}>
          <AdminCard ariaLabel={t("admin.common.tabBasic")}>
            <div {...stylex.props(styles.section)}>{t("admin.common.tabBasic")}</div>
            <div {...stylex.props(styles.grid2)}>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.label)}>{t("org.personForm.username")}</span>
                <Input
                  value={username}
                  onChange={setUsername}
                  mono
                  placeholder="wang-wei"
                  ariaLabel={t("org.personForm.username")}
                />
                <FieldHint>{t("org.personForm.usernameHint")}</FieldHint>
              </div>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.label)}>{t("org.people.colName")}</span>
                <Input value={name} onChange={setName} ariaLabel={t("org.people.colName")} />
              </div>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.label)}>{t("org.personForm.employeeNo")}</span>
                <Input value={employeeNo} onChange={setEmployeeNo} mono />
              </div>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.label)}>{t("org.personForm.mobile")}</span>
                <Input value={mobile} onChange={setMobile} />
              </div>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.label)}>{t("org.personForm.email")}</span>
                <Input value={email} onChange={setEmail} />
              </div>
              <div {...stylex.props(styles.field)}>
                <span {...stylex.props(styles.label)}>{t("org.personForm.homeRegion")}</span>
                <Input value={homeRegion} onChange={setHomeRegion} mono />
              </div>
            </div>
            <div {...stylex.props(styles.field)}>
              <span {...stylex.props(styles.label)}>{t("org.personForm.serviceRegions")}</span>
              <Input value={serviceRegions} onChange={setServiceRegions} mono />
            </div>
            <div {...stylex.props(adminStyles.note)}>{t("org.personForm.note")}</div>
          </AdminCard>
          <div style={{ height: 12 }} />
          <AdminCard ariaLabel={t("admin.org.orgRelSection")}>
            <div {...stylex.props(styles.section)}>{t("admin.org.orgRelSection")}</div>
            <div {...stylex.props(styles.relRow)}>
              {[...orgRels.entries()].map(([orgId, relType]) => (
                <Button key={orgId} size="sm" variant="ghost" onClick={() => toggleOrg(orgId)}>
                  #{orgId} ·{" "}
                  {t(
                    relType === "PRIMARY"
                      ? "admin.org.orgRelPrimary"
                      : "admin.org.orgRelConcurrent",
                  )}
                </Button>
              ))}
              {orgRels.size === 0 && (
                <span {...stylex.props(adminStyles.muted)}>{t("admin.org.orgRelEmpty")}</span>
              )}
            </div>
            <div {...stylex.props(styles.treeBox)}>
              <OrgTree selectedId={null} onSelect={(unit) => toggleOrg(unit.id)} />
            </div>
            <div {...stylex.props(adminStyles.note)}>{t("admin.org.orgRelCycleHint")}</div>
          </AdminCard>
          <div style={{ height: 12 }} />
          <AdminCard ariaLabel={t("admin.org.rolesSection")}>
            <div {...stylex.props(styles.section)}>{t("admin.org.rolesSection")}</div>
            {roles.length === 0 ? (
              <span {...stylex.props(adminStyles.muted)}>{t("admin.org.rolesEmpty")}</span>
            ) : (
              <div {...stylex.props(styles.roleRow)}>
                {roles.map((role) => (
                  <Checkbox
                    key={role.id}
                    checked={roleIds.includes(role.id)}
                    onChange={() => toggleRole(role.id)}
                    label={
                      <>
                        {role.name}
                        <span {...stylex.props(adminStyles.mono, adminStyles.muted)}>
                          {role.roleKey}
                        </span>
                      </>
                    }
                  />
                ))}
              </div>
            )}
          </AdminCard>
          {error !== "" && (
            <div {...stylex.props(styles.error)} role="alert">
              {error}
            </div>
          )}
          <div {...stylex.props(styles.footer)}>
            <Button variant="secondary" onClick={() => void navigate({ to: "/admin/org/people" })}>
              {t("admin.org.cancel")}
            </Button>
            <Button variant="primary" disabled={submitting} onClick={() => void submit()}>
              {t("admin.org.submit")}
            </Button>
          </div>
        </div>
      </div>
    </div>
  );
}
