import { Button, DataTable, PageHeader, Pagination, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useRolesPage } from "./api";
import type { Role } from "./api-types";
import { RoleFormDialog } from "./role-form-dialog";
import { AdminCard, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 角色管理页（/admin/org/roles——业务/分派角色层 kx_role，W3 面）。
// 清单服务端分页；新建（role_key 唯一 42201 回显）/ 编辑（role_key 不可改 + status 有值才变更）。
// 停用 = 引用清单提示不阻断（引用反查恒空集——消费域落码后激活）。

export function RolesPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [dialogTarget, setDialogTarget] = useState<Role | null>(null);
  const [createOpen, setCreateOpen] = useState(false);

  const rolesQuery = useRolesPage(page, pageSize);
  const rows = (rolesQuery.data?.items ?? []).filter(
    (role: Role) => showE2eFromUrl() || !isE2eName(role.roleKey, role.name),
  );
  const total = rolesQuery.data?.total ?? 0;

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.org.roles")}
        desc={t("admin.common.totalRows", { total })}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("org.roles.createRole")}
          </Button>
        }
      />
      <div {...stylex.props(adminStyles.content)}>
        <AdminCard ariaLabel={t("nav.item.admin.org.roles")}>
          <DataTable<Role>
            ariaLabel={t("nav.item.admin.org.roles")}
            loading={rolesQuery.isPending}
            rows={rows}
            rowKey={(role) => String(role.id)}
            empty={t("org.roles.empty")}
            columns={[
              { key: "roleKey", label: t("org.roles.colKey"), mono: true },
              {
                key: "name",
                label: t("org.common.nameLabel"),
                render: (role) => <span {...stylex.props(adminStyles.nameCell)}>{role.name}</span>,
              },
              {
                key: "description",
                label: t("org.common.descCol"),
                render: (role) => (
                  <span {...stylex.props(adminStyles.muted)}>{role.description ?? "—"}</span>
                ),
              },
              {
                key: "status",
                label: t("org.common.statusLabel"),
                render: (role) => (
                  <Tag tone={role.status === "ENABLED" ? "success" : "muted"} dot>
                    {t(role.status === "ENABLED" ? "org.common.enabled" : "org.common.disabled")}
                  </Tag>
                ),
              },
            ]}
            rowActions={(role) => (
              <Button size="sm" variant="secondary" onClick={() => setDialogTarget(role)}>
                {t("org.common.edit")}
              </Button>
            )}
          />
        </AdminCard>
        {total > 0 && (
          <Pagination
            page={page}
            pageSize={pageSize}
            total={total}
            onChange={(nextPage, nextPageSize) => {
              setPage(nextPage);
              setPageSize(nextPageSize);
            }}
            ariaLabel={t("nav.item.admin.org.roles")}
          />
        )}
        <div {...stylex.props(adminStyles.note)}>{t("org.roles.note")}</div>
      </div>
      {createOpen && <RoleFormDialog existing={null} onClose={() => setCreateOpen(false)} />}
      {dialogTarget !== null && (
        <RoleFormDialog existing={dialogTarget} onClose={() => setDialogTarget(null)} />
      )}
    </div>
  );
}
