import { Button, Pagination, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useRolesPage } from "./api";
import type { Role } from "./api-types";
import { RoleFormDialog } from "./role-form-dialog";

// 角色管理页（/admin/org/roles——业务/分派角色层 kx_role，W3 面）。
// 清单服务端分页；新建（role_key 唯一 42201 回显）/ 编辑（role_key 不可改 + status 有值才变更）。
// 停用 = 引用清单提示不阻断（引用反查恒空集——消费域落码后激活）。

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
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "12px 24px 16px",
  },
  inner: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  cols: {
    borderCollapse: "collapse",
    fontSize: 12.5,
    width: "100%",
  },
  colsTh: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    padding: "6px 8px",
    textAlign: "left",
  },
  colsTd: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    padding: "6px 8px",
    verticalAlign: "top",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  nameCell: {
    fontWeight: 500,
  },
  empty: {
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
  },
  badgeRow: {
    alignItems: "center",
    display: "flex",
    gap: 4,
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
});

export function RolesPage() {
  const { t } = useTranslation();
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [dialogTarget, setDialogTarget] = useState<Role | null>(null);
  const [createOpen, setCreateOpen] = useState(false);

  const rolesQuery = useRolesPage(page, pageSize);
  const rows = rolesQuery.data?.items ?? [];
  const total = rolesQuery.data?.total ?? 0;

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.roles.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("org.roles.createRole")}
            </Button>
          </div>
          <div {...stylex.props(styles.block)}>
            {rolesQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("org.common.loading")}</span>
            ) : rows.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("org.roles.empty")}</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("org.roles.colKey")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.common.nameLabel")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.common.descCol")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.common.statusLabel")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((role: Role) => (
                    <tr key={role.id}>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{role.roleKey}</td>
                      <td {...stylex.props(styles.colsTd, styles.nameCell)}>{role.name}</td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>
                        {role.description ?? "—"}
                      </td>
                      <td>
                        <span {...stylex.props(styles.badgeRow)}>
                          <Tag tone={role.status === "ENABLED" ? "success" : "muted"} dot>
                            {t(
                              role.status === "ENABLED"
                                ? "org.common.enabled"
                                : "org.common.disabled",
                            )}
                          </Tag>
                        </span>
                      </td>
                      <td>
                        <Button size="sm" variant="secondary" onClick={() => setDialogTarget(role)}>
                          {t("org.common.edit")}
                        </Button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
          {total > 0 && (
            <Pagination
              page={page}
              pageSize={pageSize}
              total={total}
              onChange={(nextPage, nextPageSize) => {
                setPage(nextPage);
                setPageSize(nextPageSize);
              }}
              ariaLabel={t("org.roles.title")}
            />
          )}
          <div {...stylex.props(styles.note)}>{t("org.roles.note")}</div>
        </div>
      </div>
      {createOpen && <RoleFormDialog existing={null} onClose={() => setCreateOpen(false)} />}
      {dialogTarget !== null && (
        <RoleFormDialog existing={dialogTarget} onClose={() => setDialogTarget(null)} />
      )}
    </div>
  );
}
