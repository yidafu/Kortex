import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Dialog, Empty, PageHeader, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import {
  crewChildrenOf,
  errText,
  useCrewTree,
  useCrewTreeMutations,
  useCrewTreeOrgUnits,
} from "./api";
import type { CrewOrgUnit, CrewTree } from "./api-types";
import { CrewTreeDialog } from "./crew-tree-dialog";
import { AdminCard, DescItem, adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 班组树详情页（/admin/org/crews/$treeKey——GET /crew-trees/{treeKey} 基本信息 +
// 树内班组层级（成员表，crew_parent_id 邻接组装）。写动作（编辑/启停/删除）自清单页迁入；
// 删除树内仍有班组 40911 阻断回显；停用 = 整树退出分派候选（可逆）。

const styles = stylex.create({
  nodeRow: {
    alignItems: "center",
    borderRadius: 6,
    display: "flex",
    gap: 8,
    minHeight: 28,
    padding: "4px 8px",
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
  treeMeta: {
    color: "var(--kx-fg-muted)",
    fontSize: 11.5,
  },
  nested: { paddingLeft: 20 },
  errorCard: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    marginTop: 12,
    padding: 10,
  },
  confirmBody: {
    fontSize: 12.5,
    lineHeight: 1.6,
  },
});

/** 树内班组层级节点（递归——原 crews-page CrewNode 迁入） */
function CrewNode(props: { unit: CrewOrgUnit; all: CrewOrgUnit[]; depth: number }) {
  const { t } = useTranslation();
  const children = crewChildrenOf(props.all, props.unit.orgId);
  const disabled = props.unit.status === "DISABLED";
  return (
    <div>
      <div {...stylex.props(styles.nodeRow)}>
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
      </div>
      {children.length > 0 && (
        <div {...stylex.props(styles.nested)}>
          {children.map((child) => (
            <CrewNode key={child.orgId} unit={child} all={props.all} depth={props.depth + 1} />
          ))}
        </div>
      )}
    </div>
  );
}

export function CrewDetailPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as { treeKey?: string };
  const treeKey = params.treeKey ?? null;

  const treeQuery = useCrewTree(treeKey);
  const tree = treeQuery.data ?? null;
  const units = useCrewTreeOrgUnits(tree?.treeKey ?? null);
  const { remove, changeStatus } = useCrewTreeMutations();

  const [editOpen, setEditOpen] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);

  const back = () => void navigate({ to: "/admin/org/crews" });

  async function doDelete(): Promise<void> {
    if (tree === null) return;
    setActionError(null);
    try {
      await remove.mutateAsync(tree.treeKey);
      toast(t("org.crews.deleted"), "success");
      back();
    } catch (e) {
      setActionError(errText(e));
      setDeleteOpen(false);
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

  const roots = crewChildrenOf(units.data ?? [], null);

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={tree?.name ?? t("page.admin.crewDetail")}
        badge={tree?.treeKey}
        status={
          tree !== null
            ? {
                label: t(tree.status === "ENABLED" ? "org.common.enabled" : "org.common.disabled"),
                tone: tree.status === "ENABLED" ? "success" : "muted",
                dot: true,
              }
            : undefined
        }
        backLabel={t("admin.org.crewBack")}
        onBack={back}
        actions={
          tree === null ? undefined : (
            <>
              <Button size="sm" variant="secondary" onClick={() => setEditOpen(true)}>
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
              <Button size="sm" variant="danger" onClick={() => setDeleteOpen(true)}>
                {t("org.common.remove")}
              </Button>
            </>
          )
        }
      />
      <div {...stylex.props(adminStyles.content)}>
        {treeQuery.isPending ? (
          <span {...stylex.props(adminStyles.muted)}>{t("org.common.loading")}</span>
        ) : tree === null ? (
          <Empty
            text={t("admin.common.notFound")}
            action={
              <Button size="sm" variant="secondary" onClick={back}>
                {t("admin.org.crewBack")}
              </Button>
            }
          />
        ) : (
          <>
            <AdminCard ariaLabel={t("page.admin.crewDetail")}>
              <div {...stylex.props(adminStyles.descGrid)}>
                <DescItem label={t("org.crews.treeKey")} mono>
                  {tree.treeKey}
                </DescItem>
                <DescItem label={t("org.common.descCol")}>{tree.description ?? "—"}</DescItem>
                <DescItem label={t("org.crews.colCount")}>{units.data?.length ?? "—"}</DescItem>
                <DescItem label={t("admin.dicts.fieldVersion")}>{tree.versionNo}</DescItem>
              </div>
              {actionError !== null && (
                <div {...stylex.props(styles.errorCard)} role="alert">
                  {actionError}
                </div>
              )}
            </AdminCard>
            <div style={{ height: 12 }} />
            <AdminCard ariaLabel={t("admin.org.crewMembers")}>
              <div {...stylex.props(adminStyles.nameCell)} style={{ marginBottom: 8 }}>
                {t("admin.org.crewMembers")}
              </div>
              {units.isPending ? (
                <span {...stylex.props(styles.nodeMuted)}>{t("org.common.loading")}</span>
              ) : (units.data ?? []).length === 0 ? (
                <span {...stylex.props(styles.nodeMuted)}>{t("org.crews.hierarchyEmpty")}</span>
              ) : (
                <div>
                  {roots.map((unit) => (
                    <CrewNode key={unit.orgId} unit={unit} all={units.data ?? []} depth={0} />
                  ))}
                </div>
              )}
            </AdminCard>
            {editOpen && <CrewTreeDialog existing={tree} onClose={() => setEditOpen(false)} />}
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
                  {t("org.crews.deleteConfirm", { name: tree.name })}
                </div>
              </Dialog>
            )}
          </>
        )}
      </div>
    </div>
  );
}
