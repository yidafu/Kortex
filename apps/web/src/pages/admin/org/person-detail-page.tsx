import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Dialog, Empty, Panel, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import {
  errText,
  usePersonDetail,
  usePersonMutations,
  usePersonProfile,
  useWorkloads,
} from "./api";
import type { PersonStatus } from "./api-types";
import { PersonFormDialog } from "./person-form-dialog";

// 人员详情页（/admin/org/people/$personId——五面聚合呈现）：
// ① 基础（person 行 + 编辑资料弹框）；② 组织归属（orgRelations × orgs 投影，主属唯一/兼职多值）；
// ③ 角色（画像 roleNames——/person-profiles 聚合，键占位回退同构）；④ 技能（详情聚合 skills）；
// ⑤ 负载（/workloads——无快照者不出现，空态「不落假 0」）。
// 排班区 = onDuty 呈现：RosterViewStub 缺位供给（onDuty null）→ 空态语义，不做排班管理页。
// 状态机 = 生命周期迁移（同态/RESIGNED 源 40901；离职终态二次确认在前端）。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  crumbbar: {
    alignItems: "center",
    display: "flex",
    gap: 10,
    padding: "8px 24px 0",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  scroll: {
    flex: 1,
    minHeight: 0,
    overflowY: "auto",
    padding: "12px 24px 16px",
  },
  card: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    margin: "0 auto",
    maxWidth: 960,
    width: "100%",
  },
  titleRow: {
    alignItems: "baseline",
    display: "flex",
    gap: 10,
  },
  title: {
    fontSize: 15,
    fontWeight: 600,
  },
  badges: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 6,
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
  },
  grid: {
    display: "flex",
    flexDirection: "column",
    gap: 6,
  },
  kvRow: {
    alignItems: "baseline",
    display: "flex",
    gap: 12,
  },
  label: {
    color: "var(--kx-fg-muted)",
    flexShrink: 0,
    fontSize: 12,
    width: 120,
  },
  value: {
    fontSize: 12.5,
    minWidth: 0,
    overflowWrap: "anywhere",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
  },
  chipRow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 6,
  },
  footer: {
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
  },
  confirmBody: {
    fontSize: 12.5,
    lineHeight: 1.6,
  },
});

function statusTone(status: PersonStatus): "success" | "warning" | "muted" {
  if (status === "ACTIVE") return "success";
  if (status === "LEAVE") return "warning";
  return "muted";
}

function Kv(props: { label: string; value: string; mono?: boolean }) {
  return (
    <div {...stylex.props(styles.kvRow)}>
      <span {...stylex.props(styles.label)}>{props.label}</span>
      <span {...stylex.props(styles.value, props.mono === true && styles.mono)}>{props.value}</span>
    </div>
  );
}

export function PersonDetailPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { personId } = useParams({ from: "/admin/org/people/$personId" });
  const id = Number(personId);
  const detail = usePersonDetail(Number.isNaN(id) ? null : id);
  const profile = usePersonProfile(Number.isNaN(id) ? null : id);
  const workloads = useWorkloads([id], !Number.isNaN(id));
  const { changeStatus } = usePersonMutations();

  const [editOpen, setEditOpen] = useState(false);
  const [resignTarget, setResignTarget] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const person = detail.data?.person ?? null;
  const snapshot = workloads.data?.find((entry) => entry.personId === id) ?? null;

  async function doStatusChange(next: PersonStatus): Promise<void> {
    if (person === null) return;
    setActionError(null);
    try {
      await changeStatus.mutateAsync({
        id: person.id,
        body: { status: next, version: person.versionNo },
      });
      toast(t("org.personDetail.statusChanged"), "success");
    } catch (e) {
      setActionError(errText(e));
    }
  }

  if (detail.isPending) {
    return (
      <div {...stylex.props(styles.page)}>
        <div {...stylex.props(styles.crumbbar)}>
          <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
          <span {...stylex.props(styles.crumbCurrent)}>{t("org.personDetail.title")}</span>
        </div>
        <div {...stylex.props(styles.scroll)}>
          <div {...stylex.props(styles.card)}>
            <span {...stylex.props(styles.value)}>{t("org.common.loading")}</span>
          </div>
        </div>
      </div>
    );
  }

  if (person === null) {
    return (
      <div {...stylex.props(styles.page)}>
        <div {...stylex.props(styles.crumbbar)}>
          <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
          <span {...stylex.props(styles.crumbCurrent)}>{t("org.personDetail.title")}</span>
        </div>
        <div {...stylex.props(styles.scroll)}>
          <Empty
            text={t("org.personDetail.notFound")}
            action={
              <Button
                size="sm"
                variant="secondary"
                onClick={() => void navigate({ to: "/admin/org/people" })}
              >
                {t("org.personDetail.backToList")}
              </Button>
            }
          />
        </div>
      </div>
    );
  }

  const relations = detail.data?.orgRelations ?? [];
  const orgs = detail.data?.orgs ?? [];
  const roleNames = profile.data?.roleNames ?? [];

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>
          管理 / {t("nav.admin.org")} / {t("org.people.title")} /{" "}
        </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.personDetail.title")}</span>
      </div>
      <div {...stylex.props(styles.scroll)}>
        <div {...stylex.props(styles.card)}>
          <div {...stylex.props(styles.titleRow)}>
            <span {...stylex.props(styles.title)}>{person.name}</span>
            <span {...stylex.props(styles.badges)}>
              <Tag tone={statusTone(person.status)} dot>
                {t(`org.people.status${person.status}`)}
              </Tag>
              <Tag tone="muted">{person.username}</Tag>
            </span>
          </div>
          <div {...stylex.props(styles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setEditOpen(true)}>
              {t("org.personDetail.opEdit")}
            </Button>
            {person.status === "ACTIVE" && (
              <Button
                size="sm"
                variant="secondary"
                disabled={changeStatus.isPending}
                onClick={() => void doStatusChange("LEAVE")}
              >
                {t("org.personDetail.statusToLeave")}
              </Button>
            )}
            {person.status === "LEAVE" && (
              <Button
                size="sm"
                variant="secondary"
                disabled={changeStatus.isPending}
                onClick={() => void doStatusChange("ACTIVE")}
              >
                {t("org.personDetail.statusToActive")}
              </Button>
            )}
            {person.status !== "RESIGNED" && (
              <Button size="sm" variant="danger" onClick={() => setResignTarget(person.name)}>
                {t("org.personDetail.statusToResigned")}
              </Button>
            )}
            <Button
              size="sm"
              variant="ghost"
              onClick={() => void navigate({ to: "/admin/org/people" })}
            >
              {t("org.personDetail.backToList")}
            </Button>
          </div>
          {actionError !== null && (
            <div role="alert" {...stylex.props(styles.value)}>
              <Tag tone="danger">{actionError}</Tag>
            </div>
          )}

          <Panel title={t("org.personDetail.facetBasic")}>
            <div {...stylex.props(styles.grid)}>
              <Kv label={t("org.personDetail.fieldUsername")} value={person.username} mono />
              <Kv
                label={t("org.personDetail.fieldEmployeeNo")}
                value={person.employeeNo ?? "—"}
                mono
              />
              <Kv
                label={t("org.personDetail.fieldStatus")}
                value={t(`org.people.status${person.status}`)}
              />
              <Kv label={t("org.personDetail.fieldMobile")} value={person.mobile ?? "—"} />
              <Kv label={t("org.personDetail.fieldEmail")} value={person.email ?? "—"} />
              <Kv
                label={t("org.personDetail.fieldHomeRegion")}
                value={person.homeRegionKey ?? "—"}
                mono
              />
              <Kv
                label={t("org.personDetail.fieldServiceRegions")}
                value={
                  person.serviceRegionKeys.length > 0 ? person.serviceRegionKeys.join(", ") : "—"
                }
                mono
              />
              <Kv label={t("org.personDetail.fieldVersion")} value={String(person.versionNo)} />
            </div>
          </Panel>

          <Panel title={t("org.personDetail.facetOrgs")}>
            {relations.length === 0 ? (
              <span {...stylex.props(styles.value)}>—</span>
            ) : (
              <div {...stylex.props(styles.chipRow)}>
                {relations.map((relation) => {
                  const org = orgs.find((entry) => entry.id === relation.orgId);
                  return (
                    <Tag
                      key={relation.id}
                      tone={relation.relType === "PRIMARY" ? "primary" : "violet"}
                    >
                      {org?.name ?? String(relation.orgId)}
                      {relation.relType === "PRIMARY"
                        ? ` · ${t("org.personDetail.primary")}`
                        : ` · ${t("org.personDetail.concurrent")}`}
                    </Tag>
                  );
                })}
              </div>
            )}
          </Panel>

          <Panel title={t("org.personDetail.facetRoles")}>
            {roleNames.length === 0 ? (
              <span {...stylex.props(styles.value)}>{t("org.personDetail.noRoles")}</span>
            ) : (
              <div {...stylex.props(styles.chipRow)}>
                {roleNames.map((roleName) => (
                  <Tag key={roleName} tone="primary">
                    {roleName}
                  </Tag>
                ))}
              </div>
            )}
          </Panel>

          <Panel title={t("org.personDetail.facetSkills")}>
            {(detail.data?.skills ?? []).length === 0 ? (
              <span {...stylex.props(styles.value)}>{t("org.personDetail.noSkills")}</span>
            ) : (
              <div {...stylex.props(styles.chipRow)}>
                {(detail.data?.skills ?? []).map((skill) => (
                  <Tag key={skill.skillKey} tone="violet">
                    {skill.skillKey} ·{" "}
                    {t("org.personDetail.skillLevel", { level: String(skill.level) })}
                  </Tag>
                ))}
              </div>
            )}
          </Panel>

          <Panel title={t("org.personDetail.facetWorkload")}>
            {snapshot === null ? (
              <Empty text={t("org.personDetail.noWorkload")} />
            ) : (
              <div {...stylex.props(styles.grid)}>
                <Kv label={t("org.workload.colInFlight")} value={String(snapshot.inFlightCount)} />
                <Kv label={t("org.workload.colSigned")} value={String(snapshot.signedCount)} />
                <Kv
                  label={t("org.workload.colCandidate")}
                  value={String(snapshot.candidateCount)}
                />
                <Kv
                  label={t("org.workload.colDelegated")}
                  value={String(snapshot.delegatedCount)}
                />
                <Kv label={t("org.workload.colSubtask")} value={String(snapshot.subtaskCount)} />
                <Kv label={t("org.workload.colUpdated")} value={snapshot.lastUpdated} mono />
              </div>
            )}
          </Panel>

          <Panel title={t("org.personDetail.rosterTitle")}>
            {profile.data?.onDuty === true ? (
              <Tag tone="success" dot>
                {t("org.personDetail.onDutyYes")}
              </Tag>
            ) : profile.data?.onDuty === false ? (
              <Tag tone="muted" dot>
                {t("org.personDetail.onDutyNo")}
              </Tag>
            ) : (
              <Empty text={t("org.personDetail.rosterUnavailable")} />
            )}
          </Panel>
        </div>
      </div>
      {editOpen && <PersonFormDialog existing={person} onClose={() => setEditOpen(false)} />}
      {resignTarget !== null && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open) setResignTarget(null);
          }}
          title={t("org.personDetail.statusToResigned")}
          width={480}
          footer={
            <div {...stylex.props(styles.footer)}>
              <Button variant="secondary" onClick={() => setResignTarget(null)}>
                {t("org.common.cancel")}
              </Button>
              <Button
                variant="danger"
                disabled={changeStatus.isPending}
                onClick={() => {
                  setResignTarget(null);
                  void doStatusChange("RESIGNED");
                }}
              >
                {t("org.common.confirm")}
              </Button>
            </div>
          }
        >
          <div {...stylex.props(styles.confirmBody)}>
            {t("org.personDetail.resignConfirm", { name: resignTarget })}
          </div>
        </Dialog>
      )}
    </div>
  );
}
