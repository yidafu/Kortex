import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Dialog, Empty, PageHeader, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useOrgBlockingItems, useOrgMutations, useOrgUnit } from "./api";
import { OrgFormDialog } from "./org-form-dialog";
import { OrgMoveDialog } from "./org-move-dialog";
import { AdminCard, DescItem, adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 组织单元详情页（/admin/org/units/$orgId——原 index 右栏详情独立成页，模板 B L1：
// PageHeader（名称 + 状态 Tag + orgKey mono badge + 返回）+ 动作区（新建子组织 = primary /
// 编辑 / 移动 / 启停 / 删除 / 在册人员深链）+ 基本信息描述列表 2 列。
// 停用被 40910 阻断 → blocking-items 清单同源呈现（阻断详情）；删除 42201 字段级阻断。

const styles = stylex.create({
  blockCard: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 6,
    marginTop: 12,
    padding: 10,
  },
  blockTitle: {
    color: "var(--kx-danger)",
    fontSize: 12.5,
    fontWeight: 500,
  },
  blockItem: {
    fontSize: 12,
  },
  blockList: {
    color: "var(--kx-fg)",
    display: "flex",
    flexDirection: "column",
    fontSize: 12,
    gap: 2,
  },
  confirmBody: {
    fontSize: 12.5,
    lineHeight: 1.6,
  },
});

export function OrgUnitDetailPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as { orgId?: string };
  const id = Number(params.orgId);

  const detail = useOrgUnit(Number.isNaN(id) ? null : id);
  const unit = detail.data ?? null;
  const [disableBlocked, setDisableBlocked] = useState(false);
  const blocking = useOrgBlockingItems(disableBlocked && unit !== null ? unit.id : null);
  const { disable, enable, remove } = useOrgMutations();

  const [createOpen, setCreateOpen] = useState(false);
  const [editOpen, setEditOpen] = useState(false);
  const [moveOpen, setMoveOpen] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);

  const back = () => void navigate({ to: "/admin/org/units" });

  async function doDisable(): Promise<void> {
    if (unit === null) return;
    setActionError(null);
    setDisableBlocked(false);
    try {
      await disable.mutateAsync({
        id: unit.id,
        body: { status: "DISABLED", version: unit.versionNo },
      });
      toast(t("org.home.statusChanged", { action: t("org.home.actionDisable") }), "success");
    } catch (e) {
      setActionError(errText(e));
      setDisableBlocked(true);
    }
  }

  async function doEnable(): Promise<void> {
    if (unit === null) return;
    setActionError(null);
    setDisableBlocked(false);
    try {
      await enable.mutateAsync({
        id: unit.id,
        body: { status: "ENABLED", version: unit.versionNo },
      });
      toast(t("org.home.statusChanged", { action: t("org.home.actionEnable") }), "success");
    } catch (e) {
      setActionError(errText(e));
    }
  }

  async function doDelete(): Promise<void> {
    if (unit === null) return;
    setActionError(null);
    try {
      await remove.mutateAsync({ id: unit.id });
      toast(t("org.home.deleted"), "success");
      setDeleteOpen(false);
      back();
    } catch (e) {
      setActionError(errText(e));
      setDeleteOpen(false);
    }
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={unit?.name ?? t("page.admin.orgUnitDetail")}
        badge={unit?.orgKey}
        status={
          unit !== null
            ? {
                label: t(unit.status === "ENABLED" ? "org.common.enabled" : "org.common.disabled"),
                tone: unit.status === "ENABLED" ? "success" : "muted",
                dot: true,
              }
            : undefined
        }
        backLabel={t("admin.org.detailBack")}
        onBack={back}
        actions={
          unit === null ? undefined : (
            <>
              <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
                {t("org.home.createChild")}
              </Button>
              <Button size="sm" variant="secondary" onClick={() => setEditOpen(true)}>
                {t("org.common.edit")}
              </Button>
              <Button size="sm" variant="secondary" onClick={() => setMoveOpen(true)}>
                {t("org.home.move")}
              </Button>
              {unit.status === "ENABLED" ? (
                <Button
                  size="sm"
                  variant="secondary"
                  disabled={disable.isPending}
                  onClick={() => void doDisable()}
                >
                  {t("org.common.disable")}
                </Button>
              ) : (
                <Button
                  size="sm"
                  variant="secondary"
                  disabled={enable.isPending}
                  onClick={() => void doEnable()}
                >
                  {t("org.common.enable")}
                </Button>
              )}
              <Button size="sm" variant="danger" onClick={() => setDeleteOpen(true)}>
                {t("org.common.remove")}
              </Button>
              <Button
                size="sm"
                variant="ghost"
                onClick={() =>
                  void navigate({
                    to: "/admin/org/people",
                    search: { orgId: String(unit.id) },
                  })
                }
              >
                {t("admin.org.viewPeople")}
              </Button>
            </>
          )
        }
      />
      <div {...stylex.props(adminStyles.content)}>
        {detail.isPending ? (
          <span {...stylex.props(adminStyles.muted)}>{t("org.common.loading")}</span>
        ) : unit === null ? (
          <Empty
            text={t("admin.common.notFound")}
            action={
              <Button size="sm" variant="secondary" onClick={back}>
                {t("admin.org.detailBack")}
              </Button>
            }
          />
        ) : (
          <>
            <AdminCard ariaLabel={t("page.admin.orgUnitDetail")}>
              <div {...stylex.props(adminStyles.descGrid)}>
                <DescItem label={t("org.home.fieldOrgKey")} mono>
                  {unit.orgKey}
                </DescItem>
                <DescItem label={t("org.home.fieldType")}>
                  <Tag tone="primary">{t(`org.home.type${unit.orgType}`)}</Tag>
                </DescItem>
                <DescItem label={t("org.home.fieldPath")} mono>
                  {unit.path}
                </DescItem>
                <DescItem label={t("org.home.fieldParent")}>
                  {unit.parentId === null || unit.parentId === undefined
                    ? t("org.home.fieldRoot")
                    : String(unit.parentId)}
                </DescItem>
                <DescItem label={t("org.home.fieldLeader")}>
                  {unit.leaderName ?? t("org.home.none")}
                </DescItem>
                <DescItem label={t("org.home.fieldSort")}>{String(unit.sortOrder)}</DescItem>
                <DescItem label={t("org.home.fieldPolicy")}>
                  {unit.departureHandoverPolicy || t("org.home.none")}
                </DescItem>
                {unit.crewTreeKey !== null && unit.crewTreeKey !== undefined && (
                  <DescItem label={t("org.home.crewTreeLabel")} mono>
                    {unit.crewTreeKey}
                  </DescItem>
                )}
                <DescItem label={t("org.home.fieldRoster")}>
                  {unit.crewGroupRosterEnabled ? t("org.home.on") : t("org.home.off")}
                </DescItem>
                <DescItem label={t("admin.dicts.fieldVersion")}>{unit.versionNo}</DescItem>
              </div>
              {actionError !== null && (
                <div {...stylex.props(styles.blockCard)} role="alert">
                  <span {...stylex.props(styles.blockTitle)}>{actionError}</span>
                  {disableBlocked && (
                    <div {...stylex.props(styles.blockList)}>
                      <span {...stylex.props(styles.blockTitle)}>
                        {t("org.home.disableBlocked")}
                      </span>
                      {blocking.isPending ? (
                        <span {...stylex.props(styles.blockItem)}>{t("org.common.loading")}</span>
                      ) : blocking.data === null || blocking.data === undefined ? (
                        <span {...stylex.props(styles.blockItem)}>
                          {t("org.home.blockingEmpty")}
                        </span>
                      ) : (
                        <>
                          <span>
                            {t("org.home.blockingPersons", {
                              count: blocking.data.persons.length,
                            })}
                          </span>
                          {blocking.data.persons.map((person) => (
                            <span key={person.personId} {...stylex.props(styles.blockItem)}>
                              · {person.name}（{person.username} / {person.status}）
                            </span>
                          ))}
                          <span>
                            {t("org.home.blockingOrgs", {
                              count: blocking.data.enabledSubOrgs.length,
                            })}
                          </span>
                          {blocking.data.enabledSubOrgs.map((org) => (
                            <span key={org.orgId} {...stylex.props(styles.blockItem)}>
                              · {org.name}（{org.orgKey}）
                            </span>
                          ))}
                        </>
                      )}
                    </div>
                  )}
                </div>
              )}
            </AdminCard>
            {createOpen && (
              <OrgFormDialog parent={unit} existing={null} onClose={() => setCreateOpen(false)} />
            )}
            {editOpen && (
              <OrgFormDialog parent={null} existing={unit} onClose={() => setEditOpen(false)} />
            )}
            {moveOpen && <OrgMoveDialog unit={unit} onClose={() => setMoveOpen(false)} />}
            {deleteOpen && (
              <Dialog
                open
                onOpenChange={(open) => {
                  if (!open) setDeleteOpen(false);
                }}
                title={t("org.common.remove")}
                width={480}
                footer={
                  <div style={{ display: "flex", gap: 8, justifyContent: "flex-end" }}>
                    <Button variant="secondary" onClick={() => setDeleteOpen(false)}>
                      {t("org.common.cancel")}
                    </Button>
                    <Button
                      variant="danger"
                      disabled={remove.isPending}
                      onClick={() => void doDelete()}
                    >
                      {t("org.common.confirm")}
                    </Button>
                  </div>
                }
              >
                <div {...stylex.props(styles.confirmBody)}>
                  {t("org.home.deleteConfirm", { name: unit.name })}
                </div>
              </Dialog>
            )}
          </>
        )}
      </div>
    </div>
  );
}
