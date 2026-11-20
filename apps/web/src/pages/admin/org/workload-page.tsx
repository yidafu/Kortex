import { Empty, Input, Pagination, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { usePersonsPage, useWorkloads } from "./api";
import type { PersonStatus } from "./api-types";

// 负载快照查询页（/admin/org/workload——GET /workloads?personIds= 批量快照 × 人员清单联排）。
// 空态语义 = 「无快照者不出现——不落假 0」：无快照人员行显「无快照」徽标（不显 0 列），
// 整页均无快照时呈 Empty。筛选 = 人员清单过滤（status/keyword）同人员清单页口径。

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
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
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
  numCell: {
    fontVariantNumeric: "tabular-nums",
  },
  badgeRow: {
    alignItems: "center",
    display: "flex",
    gap: 4,
  },
});

export function WorkloadPage() {
  const { t } = useTranslation();
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [status, setStatus] = useState<"" | PersonStatus>("");
  const [keyword, setKeyword] = useState("");

  const peopleQuery = usePersonsPage({
    page,
    pageSize,
    filters: { status, keyword },
  });
  const persons = peopleQuery.data?.items ?? [];
  const total = peopleQuery.data?.total ?? 0;
  const workloads = useWorkloads(
    persons.map((person) => person.id),
    !peopleQuery.isPending && persons.length > 0,
  );

  const snapshotOf = (personId: number) =>
    (workloads.data ?? []).find((entry) => entry.personId === personId) ?? null;
  const withSnapshot = persons.filter((person) => snapshotOf(person.id) !== null);

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.workload.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.toolrow)}>
            <Select
              value={status}
              onChange={(value) => {
                setPage(1);
                setStatus(value as PersonStatus | "");
              }}
              options={[
                { value: "", label: t("org.people.filterAll") },
                { value: "ACTIVE", label: t("org.people.statusACTIVE") },
                { value: "LEAVE", label: t("org.people.statusLEAVE") },
                { value: "RESIGNED", label: t("org.people.statusRESIGNED") },
              ]}
              ariaLabel={t("org.workload.filterStatus")}
            />
            <Input
              value={keyword}
              onChange={(value) => {
                setPage(1);
                setKeyword(value);
              }}
              placeholder={t("org.people.keywordPlaceholder")}
              ariaLabel={t("org.workload.filterKeyword")}
            />
            <span {...stylex.props(styles.hint)}>{t("org.workload.hint")}</span>
          </div>
          {persons.length === 0 && !peopleQuery.isPending ? (
            <Empty text={t("org.people.empty")} />
          ) : withSnapshot.length === 0 && !workloads.isPending ? (
            <Empty text={t("org.workload.empty")} />
          ) : (
            <>
              <div {...stylex.props(styles.block)}>
                {peopleQuery.isPending ? (
                  <span {...stylex.props(styles.muted)}>{t("org.common.loading")}</span>
                ) : (
                  <table {...stylex.props(styles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colPerson")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colInFlight")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colSigned")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colCandidate")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colDelegated")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colSubtask")}</th>
                        <th {...stylex.props(styles.colsTh)}>{t("org.workload.colUpdated")}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {persons.map((person) => {
                        const snapshot = snapshotOf(person.id);
                        return (
                          <tr key={person.id}>
                            <td {...stylex.props(styles.colsTd, styles.nameCell)}>
                              {person.name}
                              <span {...stylex.props(styles.muted, styles.mono)}>
                                {" "}
                                {person.username}
                              </span>
                            </td>
                            {snapshot === null ? (
                              <td colSpan={6}>
                                <span {...stylex.props(styles.badgeRow)}>
                                  <Tag tone="muted">{t("org.workload.noSnapshot")}</Tag>
                                </span>
                              </td>
                            ) : (
                              <>
                                <td {...stylex.props(styles.colsTd, styles.numCell)}>
                                  {snapshot.inFlightCount}
                                </td>
                                <td {...stylex.props(styles.colsTd, styles.numCell)}>
                                  {snapshot.signedCount}
                                </td>
                                <td {...stylex.props(styles.colsTd, styles.numCell)}>
                                  {snapshot.candidateCount}
                                </td>
                                <td {...stylex.props(styles.colsTd, styles.numCell)}>
                                  {snapshot.delegatedCount}
                                </td>
                                <td {...stylex.props(styles.colsTd, styles.numCell)}>
                                  {snapshot.subtaskCount}
                                </td>
                                <td {...stylex.props(styles.colsTd, styles.mono)}>
                                  {snapshot.lastUpdated}
                                </td>
                              </>
                            )}
                          </tr>
                        );
                      })}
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
                  ariaLabel={t("org.workload.title")}
                />
              )}
            </>
          )}
        </div>
      </div>
    </div>
  );
}
