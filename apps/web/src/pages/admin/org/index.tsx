import { useNavigate } from "@tanstack/react-router";
import { Button, Dialog, Empty, Panel, Split, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useOrgBlockingItems, useOrgMutations, useOrgUnit } from "./api";
import type { OrgUnit } from "./api-types";
import { OrgFormDialog } from "./org-form-dialog";
import { OrgMoveDialog } from "./org-move-dialog";
import { OrgTree } from "./org-tree";

// 组织架构页（/admin/org 管理区 landing——列表 → 详情纪律下的 L2a 同屏主从：
// 左 = 懒加载组织树；右 = 选中单元详情与操作区）。写面：
// 新建（根/子，层级矩阵预演）/ 编辑（name/sortOrder + version CAS）/ 移动子树（42210 前端预检）/
// 停用（40910 阻断 → blocking-items 清单同源呈现）/ 启用 / 删除（42201 字段级阻断）。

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
  body: {
    flex: 1,
    minHeight: 0,
    padding: "12px 24px 16px",
  },
  asidePanel: {
    height: "100%",
    overflow: "hidden",
  },
  asideHead: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 8,
  },
  asideTitle: {
    flex: 1,
    fontSize: 13,
    fontWeight: 600,
  },
  mainScroll: {
    overflowY: "auto",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 12,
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
    gap: 6,
  },
  grid: {
    display: "flex",
    flexDirection: "column",
    gap: 6,
    marginTop: 10,
  },
  row: {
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
  footer: {
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
  },
});

function kv(label: string, value: string, mono = false) {
  return (
    <div key={label} {...stylex.props(styles.row)}>
      <span {...stylex.props(styles.label)}>{label}</span>
      <span {...stylex.props(styles.value, mono && styles.mono)}>{value}</span>
    </div>
  );
}

export function OrgAdminPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const [createParent, setCreateParent] = useState<OrgUnit | null>(null);
  const [editTarget, setEditTarget] = useState<OrgUnit | null>(null);
  const [moveTarget, setMoveTarget] = useState<OrgUnit | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<OrgUnit | null>(null);
  /** 40910 阻断提示位（停用被拒后展开 blocking-items 同源清单） */
  const [disableBlocked, setDisableBlocked] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const detail = useOrgUnit(selectedId);
  const unit = detail.data ?? null;
  const blocking = useOrgBlockingItems(disableBlocked !== null ? selectedId : null);
  const { disable, enable, remove } = useOrgMutations();

  function select(next: OrgUnit): void {
    setSelectedId(next.id);
    setDisableBlocked(null);
    setActionError(null);
  }

  async function doDisable(): Promise<void> {
    if (unit === null) return;
    setActionError(null);
    setDisableBlocked(null);
    try {
      await disable.mutateAsync({
        id: unit.id,
        body: { status: "DISABLED", version: unit.versionNo },
      });
      toast(t("org.home.statusChanged", { action: t("org.home.actionDisable") }), "success");
    } catch (e) {
      setActionError(errText(e));
      setDisableBlocked("blocked");
    }
  }

  async function doEnable(): Promise<void> {
    if (unit === null) return;
    setActionError(null);
    setDisableBlocked(null);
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
    if (deleteTarget === null) return;
    setActionError(null);
    try {
      await remove.mutateAsync({ id: deleteTarget.id });
      toast(t("org.home.deleted"), "success");
      setDeleteTarget(null);
      setSelectedId(null);
    } catch (e) {
      setActionError(errText(e));
      setDeleteTarget(null);
    }
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.home.title")}</span>
      </div>
      <div {...stylex.props(styles.body)}>
        <Split
          asideSide="left"
          asideWidth={300}
          aside={
            <div {...stylex.props(styles.asidePanel)}>
              <div {...stylex.props(styles.asideHead)}>
                <span {...stylex.props(styles.asideTitle)}>{t("org.home.title")}</span>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    setCreateParent(null);
                    setCreateOpen(true);
                  }}
                >
                  {t("org.home.createRoot")}
                </Button>
              </div>
              <Panel>
                <OrgTree selectedId={selectedId} onSelect={select} />
              </Panel>
            </div>
          }
          main={
            <div {...stylex.props(styles.mainScroll)}>
              {unit === null ? (
                <Empty text={t("org.home.pickHint")} />
              ) : (
                <div>
                  <div {...stylex.props(styles.titleRow)}>
                    <span {...stylex.props(styles.title)}>{unit.name}</span>
                    <span {...stylex.props(styles.badges)}>
                      <Tag tone="primary">{t(`org.home.type${unit.orgType}`)}</Tag>
                      <Tag tone={unit.status === "ENABLED" ? "success" : "muted"} dot>
                        {t(
                          unit.status === "ENABLED" ? "org.common.enabled" : "org.common.disabled",
                        )}
                      </Tag>
                    </span>
                  </div>
                  <div {...stylex.props(styles.toolrow)}>
                    <Button
                      size="sm"
                      variant="primary"
                      onClick={() => {
                        setCreateParent(unit);
                        setCreateOpen(true);
                      }}
                    >
                      {t("org.home.createChild")}
                    </Button>
                    <Button size="sm" variant="secondary" onClick={() => setEditTarget(unit)}>
                      {t("org.common.edit")}
                    </Button>
                    <Button size="sm" variant="secondary" onClick={() => setMoveTarget(unit)}>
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
                    <Button size="sm" variant="danger" onClick={() => setDeleteTarget(unit)}>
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
                      {t("org.home.viewPeople")}
                    </Button>
                  </div>
                  <div {...stylex.props(styles.grid)}>
                    {kv(t("org.home.fieldOrgKey"), unit.orgKey, true)}
                    {kv(t("org.home.fieldType"), t(`org.home.type${unit.orgType}`))}
                    {kv(t("org.home.fieldPath"), unit.path, true)}
                    {kv(
                      t("org.home.fieldParent"),
                      unit.parentId === null || unit.parentId === undefined
                        ? t("org.home.fieldRoot")
                        : String(unit.parentId),
                    )}
                    {kv(t("org.home.fieldLeader"), unit.leaderName ?? t("org.home.none"))}
                    {kv(t("org.home.fieldSort"), String(unit.sortOrder))}
                    {kv(
                      t("org.home.fieldPolicy"),
                      unit.departureHandoverPolicy || t("org.home.none"),
                    )}
                    {unit.crewTreeKey !== null && unit.crewTreeKey !== undefined
                      ? kv(t("org.home.crewTreeLabel"), unit.crewTreeKey, true)
                      : null}
                    {kv(
                      t("org.home.fieldRoster"),
                      unit.crewGroupRosterEnabled ? t("org.home.on") : t("org.home.off"),
                    )}
                  </div>
                  {actionError !== null && (
                    <div {...stylex.props(styles.blockCard)} role="alert">
                      <span {...stylex.props(styles.blockTitle)}>{actionError}</span>
                      {disableBlocked !== null && (
                        <div {...stylex.props(styles.blockList)}>
                          <span {...stylex.props(styles.blockTitle)}>
                            {t("org.home.disableBlocked")}
                          </span>
                          {blocking.isPending ? (
                            <span {...stylex.props(styles.blockItem)}>
                              {t("org.common.loading")}
                            </span>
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
                </div>
              )}
            </div>
          }
        />
      </div>
      {createOpen && (
        <OrgFormDialog parent={createParent} existing={null} onClose={() => setCreateOpen(false)} />
      )}
      {editTarget !== null && (
        <OrgFormDialog existing={editTarget} parent={null} onClose={() => setEditTarget(null)} />
      )}
      {moveTarget !== null && (
        <OrgMoveDialog unit={moveTarget} onClose={() => setMoveTarget(null)} />
      )}
      {deleteTarget !== null && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open) setDeleteTarget(null);
          }}
          title={t("org.common.remove")}
          width={480}
          footer={
            <div {...stylex.props(styles.footer)}>
              <Button variant="secondary" onClick={() => setDeleteTarget(null)}>
                {t("org.common.cancel")}
              </Button>
              <Button variant="danger" disabled={remove.isPending} onClick={() => void doDelete()}>
                {t("org.common.confirm")}
              </Button>
            </div>
          }
        >
          <div {...stylex.props(styles.confirmBody)}>
            {t("org.home.deleteConfirm", { name: deleteTarget.name })}
          </div>
        </Dialog>
      )}
    </div>
  );
}
