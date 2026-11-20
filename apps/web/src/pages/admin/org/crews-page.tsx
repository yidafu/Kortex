import { Button, Dialog, Empty, Panel, Split, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import {
  crewChildrenOf,
  errText,
  useCrewTreeMutations,
  useCrewTreeOrgUnits,
  useCrewTrees,
} from "./api";
import type { CrewOrgUnit, CrewTree } from "./api-types";
import { CrewTreeDialog } from "./crew-tree-dialog";

// 班组管理页（/admin/org/crews——D17 班组树 = 任务域载体）。左 = 树清单（含 crewCount）；
// 右 = 选中树详情 + 树内班组层级（crew_parent_id 邻接组装）。写面 = 树 CRUD +
// 停用/启用（整树退出分派候选，可逆）；树内班组行的建设走组织架构页（CREW + tree_key，
// 层级矩阵 CREW=COMPANY,DEPT）随排班批扩充。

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
  treeWrap: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    marginTop: 12,
    padding: 12,
  },
  nodeRow: {
    alignItems: "center",
    borderRadius: 6,
    display: "flex",
    gap: 8,
    minHeight: 28,
    paddingRight: 8,
  },
  nodeSelected: {
    backgroundColor: "var(--kx-primary-soft)",
  },
  nodeName: {
    fontSize: 12.5,
  },
  nodeMuted: {
    color: "var(--kx-fg-muted)",
  },
  nodeKey: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11.5,
  },
  treeItemBtn: {
    backgroundColor: "transparent",
    borderColor: "transparent",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    fontSize: 12.5,
    padding: "4px 8px",
    textAlign: "left",
    width: "100%",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
  },
  treeItemSelected: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "var(--kx-primary)",
  },
  treeMeta: {
    color: "var(--kx-fg-muted)",
    fontSize: 11.5,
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

/** 树内班组层级节点（递归） */
function CrewNode(props: {
  unit: CrewOrgUnit;
  all: CrewOrgUnit[];
  depth: number;
  selectedId: number | null;
  onSelect: (unit: CrewOrgUnit) => void;
}) {
  const { t } = useTranslation();
  const children = crewChildrenOf(props.all, props.unit.orgId);
  const disabled = props.unit.status === "DISABLED";
  return (
    <div>
      <button
        type="button"
        {...stylex.props(
          styles.treeItemBtn,
          props.selectedId === props.unit.orgId && styles.treeItemSelected,
        )}
        onClick={() => props.onSelect(props.unit)}
      >
        <span {...stylex.props(styles.nodeName, disabled && styles.nodeMuted)}>
          {props.unit.name}
        </span>{" "}
        <span {...stylex.props(styles.nodeKey)}>{props.unit.orgKey}</span>
        {props.unit.leaderName !== null && props.unit.leaderName !== undefined && (
          <span {...stylex.props(styles.treeMeta)}>
            {" "}
            · {t("org.crews.leaderLabel")} {props.unit.leaderName}
          </span>
        )}
        {disabled && <span {...stylex.props(styles.nodeMuted)}> · {t("org.common.disabled")}</span>}
      </button>
      {children.length > 0 && (
        <div style={{ paddingLeft: 20 }}>
          {children.map((child) => (
            <CrewNode
              key={child.orgId}
              unit={child}
              all={props.all}
              depth={props.depth + 1}
              selectedId={props.selectedId}
              onSelect={props.onSelect}
            />
          ))}
        </div>
      )}
    </div>
  );
}

export function CrewTreesPage() {
  const { t } = useTranslation();
  const treesQuery = useCrewTrees();
  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [selectedCrewId, setSelectedCrewId] = useState<number | null>(null);
  const [dialogTarget, setDialogTarget] = useState<CrewTree | null>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const [deleteTarget, setDeleteTarget] = useState<CrewTree | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const tree = treesQuery.data?.find((entry) => entry.tree.treeKey === selectedKey)?.tree ?? null;
  const crewCount = treesQuery.data?.find((entry) => entry.tree.treeKey === selectedKey)?.crewCount;
  const units = useCrewTreeOrgUnits(selectedKey);
  const { remove, changeStatus } = useCrewTreeMutations();

  const roots = crewChildrenOf(units.data ?? [], null);

  async function doDelete(): Promise<void> {
    if (deleteTarget === null) return;
    setActionError(null);
    try {
      await remove.mutateAsync(deleteTarget.treeKey);
      toast(t("org.crews.deleted"), "success");
      setDeleteTarget(null);
      if (selectedKey === deleteTarget.treeKey) {
        setSelectedKey(null);
        setSelectedCrewId(null);
      }
    } catch (e) {
      setActionError(errText(e));
      setDeleteTarget(null);
    }
  }

  async function toggleStatus(target: CrewTree): Promise<void> {
    setActionError(null);
    const next = target.status === "ENABLED" ? "DISABLED" : "ENABLED";
    try {
      await changeStatus.mutateAsync({
        treeKey: target.treeKey,
        body: { status: next, version: target.versionNo },
      });
      toast(
        t("org.crews.statusChanged", {
          action: t(next === "DISABLED" ? "org.crews.actionDisable" : "org.crews.actionEnable"),
        }),
        "success",
      );
    } catch (e) {
      setActionError(errText(e));
    }
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.crews.title")}</span>
      </div>
      <div {...stylex.props(styles.body)}>
        <Split
          asideSide="left"
          asideWidth={300}
          aside={
            <div {...stylex.props(styles.asidePanel)}>
              <div {...stylex.props(styles.asideHead)}>
                <span {...stylex.props(styles.asideTitle)}>{t("org.crews.title")}</span>
                <Button size="sm" variant="secondary" onClick={() => setCreateOpen(true)}>
                  {t("org.crews.createTree")}
                </Button>
              </div>
              <Panel>
                <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
                  {treesQuery.isPending ? (
                    <span {...stylex.props(styles.nodeMuted)}>{t("org.common.loading")}</span>
                  ) : (treesQuery.data ?? []).length === 0 ? (
                    <span {...stylex.props(styles.nodeMuted)}>{t("org.crews.pickHint")}</span>
                  ) : (
                    (treesQuery.data ?? []).map((entry) => (
                      <button
                        key={entry.tree.treeKey}
                        type="button"
                        {...stylex.props(
                          styles.treeItemBtn,
                          selectedKey === entry.tree.treeKey && styles.treeItemSelected,
                        )}
                        onClick={() => {
                          setSelectedKey(entry.tree.treeKey);
                          setSelectedCrewId(null);
                        }}
                      >
                        <div>
                          {entry.tree.name}
                          {entry.tree.status === "DISABLED" && (
                            <span {...stylex.props(styles.nodeMuted)}>
                              {" "}
                              · {t("org.common.disabled")}
                            </span>
                          )}
                        </div>
                        <div {...stylex.props(styles.treeMeta)}>
                          {entry.tree.treeKey} · {t("org.crews.colCount")} {entry.crewCount}
                        </div>
                      </button>
                    ))
                  )}
                </div>
              </Panel>
            </div>
          }
          main={
            <div {...stylex.props(styles.mainScroll)}>
              {tree === null ? (
                <Empty text={t("org.crews.pickHint")} />
              ) : (
                <div>
                  <div {...stylex.props(styles.titleRow)}>
                    <span {...stylex.props(styles.title)}>{tree.name}</span>
                    <span {...stylex.props(styles.badges)}>
                      <Tag tone={tree.status === "ENABLED" ? "success" : "muted"} dot>
                        {t(
                          tree.status === "ENABLED" ? "org.common.enabled" : "org.common.disabled",
                        )}
                      </Tag>
                      <Tag tone="violet">{`${t("org.crews.colCount")} ${crewCount ?? 0}`}</Tag>
                    </span>
                  </div>
                  <div {...stylex.props(styles.toolrow)}>
                    <Button size="sm" variant="secondary" onClick={() => setDialogTarget(tree)}>
                      {t("org.common.edit")}
                    </Button>
                    <Button
                      size="sm"
                      variant="secondary"
                      disabled={changeStatus.isPending}
                      onClick={() => void toggleStatus(tree)}
                    >
                      {tree.status === "ENABLED" ? t("org.common.disable") : t("org.common.enable")}
                    </Button>
                    <Button size="sm" variant="danger" onClick={() => setDeleteTarget(tree)}>
                      {t("org.common.remove")}
                    </Button>
                  </div>
                  <div {...stylex.props(styles.grid)}>
                    <div {...stylex.props(styles.kvRow)}>
                      <span {...stylex.props(styles.label)}>{t("org.crews.treeKey")}</span>
                      <span {...stylex.props(styles.value, styles.mono)}>{tree.treeKey}</span>
                    </div>
                    <div {...stylex.props(styles.kvRow)}>
                      <span {...stylex.props(styles.label)}>{t("org.common.descCol")}</span>
                      <span {...stylex.props(styles.value)}>{tree.description ?? "—"}</span>
                    </div>
                  </div>
                  {actionError !== null && (
                    <div {...stylex.props(styles.blockCard)} role="alert">
                      <span {...stylex.props(styles.blockTitle)}>{actionError}</span>
                    </div>
                  )}
                  <div {...stylex.props(styles.treeWrap)}>
                    <div {...stylex.props(styles.titleRow)}>
                      <span {...stylex.props(styles.title)}>{t("org.crews.hierarchyTitle")}</span>
                    </div>
                    {units.isPending ? (
                      <span {...stylex.props(styles.nodeMuted)}>{t("org.common.loading")}</span>
                    ) : (units.data ?? []).length === 0 ? (
                      <span {...stylex.props(styles.nodeMuted)}>
                        {t("org.crews.hierarchyEmpty")}
                      </span>
                    ) : (
                      <div style={{ marginTop: 8 }}>
                        {roots.map((unit) => (
                          <CrewNode
                            key={unit.orgId}
                            unit={unit}
                            all={units.data ?? []}
                            depth={0}
                            selectedId={selectedCrewId}
                            onSelect={(next) => setSelectedCrewId(next.orgId)}
                          />
                        ))}
                      </div>
                    )}
                  </div>
                </div>
              )}
            </div>
          }
        />
      </div>
      {createOpen && <CrewTreeDialog existing={null} onClose={() => setCreateOpen(false)} />}
      {dialogTarget !== null && (
        <CrewTreeDialog existing={dialogTarget} onClose={() => setDialogTarget(null)} />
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
            {t("org.crews.deleteConfirm", { name: deleteTarget.name })}
          </div>
        </Dialog>
      )}
    </div>
  );
}
