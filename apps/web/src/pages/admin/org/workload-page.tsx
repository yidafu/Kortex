import { DataTable, Empty, Input, PageHeader, Pagination, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { usePersonsPage, useWorkloads } from "./api";
import type { PersonStatus } from "./api-types";
import { AdminCard, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { fmtCount, isE2eName } from "../../../lib/fmt";

// 负载快照页（/admin/org/workload——dashboard 档：KPI 行（模板 E）+ DataTable 明细）。
// GET /workloads?personIds= 批量快照 × 人员清单联排。空态语义 = 「无快照者不出现——不落假 0」：
// 无快照人员行显「无快照」徽标（不显 0 列），整页均无快照时呈 Empty。
// 筛选 = 人员清单过滤（status/keyword）同人员清单页口径；E2E 命名空间默认过滤。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  kpiRow: { display: "flex", flexWrap: "wrap", gap: 8, marginBottom: 10 },
  kpiCard: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    gap: 4,
    minWidth: 150,
    padding: "10px 14px",
  },
  kpiLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  kpiValue: { fontVariantNumeric: "tabular-nums", fontSize: 18, fontWeight: 600 },
});

type WorkloadRow = {
  personId: number;
  name: string;
  username: string;
  snapshot: {
    inFlightCount: number;
    signedCount: number;
    candidateCount: number;
    delegatedCount: number;
    subtaskCount: number;
    lastUpdated: string;
  } | null;
};

export function WorkloadPage() {
  ensureAdminStrings();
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
  const persons = (peopleQuery.data?.items ?? []).filter(
    (person) => showE2eFromUrl() || !isE2eName(person.name, person.username),
  );
  const total = peopleQuery.data?.total ?? 0;
  const workloads = useWorkloads(
    persons.map((person) => person.id),
    !peopleQuery.isPending && persons.length > 0,
  );

  const snapshotOf = (personId: number) =>
    (workloads.data ?? []).find((entry) => entry.personId === personId) ?? null;
  const rows: WorkloadRow[] = persons.map((person) => ({
    personId: person.id,
    name: person.name,
    username: person.username,
    snapshot: snapshotOf(person.id),
  }));
  const withSnapshot = rows.filter((row) => row.snapshot !== null);
  const sumInFlight = withSnapshot.reduce(
    (acc, row) => acc + (row.snapshot?.inFlightCount ?? 0),
    0,
  );
  const sumCandidate = withSnapshot.reduce(
    (acc, row) => acc + (row.snapshot?.candidateCount ?? 0),
    0,
  );

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader title={t("nav.item.admin.org.workload")} desc={t("org.workload.hint")} />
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
          size="sm"
          width={160}
        />
        <Input
          value={keyword}
          onChange={(value) => {
            setPage(1);
            setKeyword(value);
          }}
          placeholder={t("org.people.keywordPlaceholder")}
          ariaLabel={t("org.workload.filterKeyword")}
          size="sm"
          width={220}
        />
      </div>
      {persons.length === 0 && !peopleQuery.isPending ? (
        <Empty text={t("org.people.empty")} />
      ) : withSnapshot.length === 0 && !workloads.isPending ? (
        <Empty text={t("org.workload.empty")} />
      ) : (
        <>
          <div {...stylex.props(styles.kpiRow)}>
            <div {...stylex.props(styles.kpiCard)}>
              <span {...stylex.props(styles.kpiLabel)}>{t("admin.org.workloadKpiPersons")}</span>
              <span {...stylex.props(styles.kpiValue)}>{fmtCount(total)}</span>
            </div>
            <div {...stylex.props(styles.kpiCard)}>
              <span {...stylex.props(styles.kpiLabel)}>
                {t("admin.org.workloadKpiWithSnapshot")}
              </span>
              <span {...stylex.props(styles.kpiValue)}>{fmtCount(withSnapshot.length)}</span>
            </div>
            <div {...stylex.props(styles.kpiCard)}>
              <span {...stylex.props(styles.kpiLabel)}>{t("admin.org.workloadKpiInFlight")}</span>
              <span {...stylex.props(styles.kpiValue)}>{fmtCount(sumInFlight)}</span>
            </div>
            <div {...stylex.props(styles.kpiCard)}>
              <span {...stylex.props(styles.kpiLabel)}>{t("admin.org.workloadKpiCandidate")}</span>
              <span {...stylex.props(styles.kpiValue)}>{fmtCount(sumCandidate)}</span>
            </div>
          </div>
          <AdminCard ariaLabel={t("nav.item.admin.org.workload")}>
            <DataTable<WorkloadRow>
              ariaLabel={t("nav.item.admin.org.workload")}
              loading={peopleQuery.isPending}
              rows={rows}
              rowKey={(row) => String(row.personId)}
              empty={t("org.workload.empty")}
              columns={[
                {
                  key: "name",
                  label: t("org.workload.colPerson"),
                  render: (row) => (
                    <span>
                      <span {...stylex.props(adminStyles.nameCell)}>{row.name}</span>
                      <span {...stylex.props(adminStyles.mono, adminStyles.muted)}>
                        {" "}
                        {row.username}
                      </span>
                    </span>
                  ),
                },
                {
                  key: "inFlightCount",
                  label: t("org.workload.colInFlight"),
                  align: "right",
                  render: (row) =>
                    row.snapshot === null ? (
                      <Tag tone="muted">{t("org.workload.noSnapshot")}</Tag>
                    ) : (
                      String(row.snapshot.inFlightCount)
                    ),
                },
                {
                  key: "signedCount",
                  label: t("org.workload.colSigned"),
                  align: "right",
                  render: (row) => (row.snapshot === null ? "" : String(row.snapshot.signedCount)),
                },
                {
                  key: "candidateCount",
                  label: t("org.workload.colCandidate"),
                  align: "right",
                  render: (row) =>
                    row.snapshot === null ? "" : String(row.snapshot.candidateCount),
                },
                {
                  key: "delegatedCount",
                  label: t("org.workload.colDelegated"),
                  align: "right",
                  render: (row) =>
                    row.snapshot === null ? "" : String(row.snapshot.delegatedCount),
                },
                {
                  key: "subtaskCount",
                  label: t("org.workload.colSubtask"),
                  align: "right",
                  render: (row) => (row.snapshot === null ? "" : String(row.snapshot.subtaskCount)),
                },
                {
                  key: "lastUpdated",
                  label: t("org.workload.colUpdated"),
                  align: "right",
                  render: (row) =>
                    row.snapshot === null ? (
                      ""
                    ) : (
                      <span {...stylex.props(adminStyles.mono)}>{row.snapshot.lastUpdated}</span>
                    ),
                },
              ]}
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
              ariaLabel={t("nav.item.admin.org.workload")}
            />
          )}
        </>
      )}
    </div>
  );
}
