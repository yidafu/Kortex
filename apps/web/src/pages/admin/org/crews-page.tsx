import { useNavigate } from "@tanstack/react-router";
import { Button, DataTable, PageHeader, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useCrewTrees } from "./api";
import type { CrewTreeWithCount } from "./api-types";
import { CrewTreeDialog } from "./crew-tree-dialog";
import { AdminCard, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 班组管理页（/admin/org/crews——列表 → 详情纪律：班组树清单页，行点击进
// /admin/org/crews/$treeKey 详情（crew-detail.tsx 承载树信息 + 树内班组层级 + 写动作）。
// 新建班组树 = PageHeader 主操作（CrewTreeDialog）。

export function CrewTreesPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [createOpen, setCreateOpen] = useState(false);

  const treesQuery = useCrewTrees();
  const rows = (treesQuery.data ?? []).filter(
    (entry) => showE2eFromUrl() || !isE2eName(entry.tree.name, entry.tree.treeKey),
  );
  const total = rows.length;

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.org.crews")}
        desc={t("admin.common.totalRows", { total })}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("org.crews.createTree")}
          </Button>
        }
      />
      <div {...stylex.props(adminStyles.content)}>
        <AdminCard ariaLabel={t("nav.item.admin.org.crews")}>
          <DataTable<CrewTreeWithCount>
            ariaLabel={t("nav.item.admin.org.crews")}
            loading={treesQuery.isPending}
            rows={rows}
            rowKey={(entry) => entry.tree.treeKey}
            empty={t("org.crews.pickHint")}
            onRowClick={(entry) =>
              void navigate({
                to: "/admin/org/crews/$treeKey",
                params: { treeKey: entry.tree.treeKey },
              })
            }
            columns={[
              {
                key: "name",
                label: t("org.crews.colTree"),
                render: (entry) => (
                  <span {...stylex.props(adminStyles.nameCell)}>
                    {entry.tree.name}
                    {entry.tree.status === "DISABLED" && (
                      <span {...stylex.props(adminStyles.muted)}>
                        {" "}
                        · {t("org.common.disabled")}
                      </span>
                    )}
                  </span>
                ),
              },
              {
                key: "treeKey",
                label: t("org.crews.treeKey"),
                mono: true,
                render: (entry) => entry.tree.treeKey,
              },
              {
                key: "crewCount",
                label: t("org.crews.colCount"),
                align: "right",
                render: (entry) => String(entry.crewCount),
              },
              {
                key: "status",
                label: t("org.common.statusLabel"),
                render: (entry) => (
                  <Tag tone={entry.tree.status === "ENABLED" ? "success" : "muted"} dot>
                    {t(
                      entry.tree.status === "ENABLED"
                        ? "org.common.enabled"
                        : "org.common.disabled",
                    )}
                  </Tag>
                ),
              },
              {
                key: "description",
                label: t("org.common.descCol"),
                render: (entry) => (
                  <span {...stylex.props(adminStyles.muted)}>{entry.tree.description ?? "—"}</span>
                ),
              },
            ]}
          />
        </AdminCard>
        <div {...stylex.props(adminStyles.note)}>{t("org.crews.disableNote")}</div>
      </div>
      {createOpen && <CrewTreeDialog existing={null} onClose={() => setCreateOpen(false)} />}
    </div>
  );
}
