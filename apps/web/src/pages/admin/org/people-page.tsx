import { useLocation, useNavigate } from "@tanstack/react-router";
import { Button, Input, Pagination, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import { EMPTY_PERSON_FILTERS, usePersonsPage } from "./api";
import type { Person, PersonStatus } from "./api-types";
import { PersonFormDialog } from "./person-form-dialog";

// 人员清单页（/admin/org/people——服务端分页 + filter DSL：status:eq:X 与 name:contains:kw，
// 白名单外字段/算子后端 42201）。orgId 深链（组织架构页「查看在册人员」）= orgId:eq: 主属∪兼职
// 命中口径（契约 listPersons filter 注记）。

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
});

function statusTone(status: PersonStatus): "success" | "warning" | "muted" {
  if (status === "ACTIVE") return "success";
  if (status === "LEAVE") return "warning";
  return "muted";
}

export function PeopleListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  // orgId 深链（组织架构页「查看在册人员」——useLocation().search 直读原始查询串：
  // TanStack 对未注册 validateSearch 的路由会把 search 收敛为 {}，原始串才是稳定载体；
  // 运行时形态守卫：多值/畸形取首个 string）
  const location = useLocation();
  const orgIdParam = useMemo(() => {
    const raw = new URLSearchParams(location.search).get("orgId");
    return raw ?? undefined;
  }, [location.search]);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [filters, setFilters] = useState(EMPTY_PERSON_FILTERS);
  const [createOpen, setCreateOpen] = useState(false);

  // orgId 深链：filter 追加 orgId:eq:{id}（主属 ∪ 兼职命中——契约注记口径）
  const activeFilters =
    orgIdParam !== undefined && orgIdParam !== "" ? { ...filters, orgId: orgIdParam } : filters;
  const peopleQuery = usePersonsPage({ page, pageSize, filters: activeFilters });
  const rows = peopleQuery.data?.items ?? [];
  const total = peopleQuery.data?.total ?? 0;

  function statusLabel(status: PersonStatus): string {
    return t(`org.people.status${status}`);
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.people.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("org.people.createPerson")}
            </Button>
            <Select
              value={filters.status}
              onChange={(value) => {
                setPage(1);
                setFilters((prev) => ({ ...prev, status: value as PersonStatus | "" }));
              }}
              options={[
                { value: "", label: t("org.people.filterAll") },
                { value: "ACTIVE", label: t("org.people.statusACTIVE") },
                { value: "LEAVE", label: t("org.people.statusLEAVE") },
                { value: "RESIGNED", label: t("org.people.statusRESIGNED") },
              ]}
              ariaLabel={t("org.people.filterStatus")}
            />
            <Input
              value={filters.keyword}
              onChange={(value) => {
                setPage(1);
                setFilters((prev) => ({ ...prev, keyword: value }));
              }}
              placeholder={t("org.people.keywordPlaceholder")}
              ariaLabel={t("org.people.filterKeyword")}
            />
          </div>
          <div {...stylex.props(styles.block)}>
            {peopleQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("org.common.loading")}</span>
            ) : rows.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("org.people.empty")}</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("org.people.colName")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.people.colUsername")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.people.colEmployeeNo")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.people.colStatus")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.people.colMobile")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("org.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((person: Person) => (
                    <tr key={person.id}>
                      <td {...stylex.props(styles.colsTd, styles.nameCell)}>{person.name}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{person.username}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>
                        {person.employeeNo ?? "—"}
                      </td>
                      <td>
                        <span {...stylex.props(styles.badgeRow)}>
                          <Tag tone={statusTone(person.status)} dot>
                            {statusLabel(person.status)}
                          </Tag>
                        </span>
                      </td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>{person.mobile ?? "—"}</td>
                      <td>
                        <Button
                          size="sm"
                          variant="secondary"
                          onClick={() =>
                            void navigate({
                              to: "/admin/org/people/$personId",
                              params: { personId: String(person.id) },
                            })
                          }
                        >
                          {t("org.people.detail")}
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
              ariaLabel={t("org.people.title")}
            />
          )}
        </div>
      </div>
      {createOpen && <PersonFormDialog existing={null} onClose={() => setCreateOpen(false)} />}
    </div>
  );
}
