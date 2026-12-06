import { useParams } from "@tanstack/react-router";
import { Empty } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useWorkloads } from "./api";
import { PersonDetailScaffold } from "./person-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";

// 人员详情·负载页签（/admin/org/people/$personId/workload——/workloads 快照；
// 无快照者不出现，空态「不落假 0」语义保持。

export function PersonWorkloadTab() {
  const params = useParams({ strict: false }) as { personId?: string };
  const personId = params.personId ?? "";
  const { t } = useTranslation();
  const id = Number(personId);
  const workloads = useWorkloads([id], !Number.isNaN(id));
  const snapshot = workloads.data?.find((entry) => entry.personId === id) ?? null;

  return (
    <PersonDetailScaffold activeKey="workload">
      {snapshot === null ? (
        <Empty text={t("org.personDetail.noWorkload")} />
      ) : (
        <AdminCard ariaLabel={t("org.personDetail.facetWorkload")}>
          <div {...stylex.props(adminStyles.descGrid)}>
            <DescItem label={t("org.workload.colInFlight")}>
              {String(snapshot.inFlightCount)}
            </DescItem>
            <DescItem label={t("org.workload.colSigned")}>{String(snapshot.signedCount)}</DescItem>
            <DescItem label={t("org.workload.colCandidate")}>
              {String(snapshot.candidateCount)}
            </DescItem>
            <DescItem label={t("org.workload.colDelegated")}>
              {String(snapshot.delegatedCount)}
            </DescItem>
            <DescItem label={t("org.workload.colSubtask")}>
              {String(snapshot.subtaskCount)}
            </DescItem>
            <DescItem label={t("org.workload.colUpdated")} mono>
              {snapshot.lastUpdated}
            </DescItem>
          </div>
        </AdminCard>
      )}
    </PersonDetailScaffold>
  );
}
