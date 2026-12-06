// 工单详情 · 审批与闸页签（路由布局方案 §4.1——transitions 状态轨迹表 + gates 闸位记录表；
// 数据 = GET /form-data/{businessKey}/transitions 与 /gates（runtime-client 单点）。
// 子路由组件由主会话接线（C1）：/workbench/orders/$businessKey/approvals。
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { ensureWorkbenchStrings } from "../../strings";
import { DataTable, Panel, Tag } from "@kortex/ui";
import { fmtDateTime } from "../../../../lib/fmt";
import { listOrderGates, listOrderTransitions } from "../../runtime-client";
import type { GateView } from "../../runtime-client";
import { statusWordOf } from "./detail-model";

const styles = stylex.create({
  stack: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
});

function gateWordOf(t: (key: string) => string, code: string): string {
  const word = t(`workbench.detailTabs.gate${code}`);
  return word.startsWith("workbench.detailTabs.gate") ? code : word;
}

export function OrderApprovalsTab({ businessKey }: { businessKey: string }) {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const transitions = useQuery({
    queryKey: ["order-transitions", businessKey],
    queryFn: () => listOrderTransitions(businessKey),
    retry: false,
  });
  const gates = useQuery({
    queryKey: ["order-gates", businessKey],
    queryFn: () => listOrderGates(businessKey),
    retry: false,
  });

  const transitionRows = transitions.data?.items ?? [];
  const gateRows = gates.data ?? [];

  return (
    <div {...stylex.props(styles.stack)}>
      <Panel title={t("workbench.detailTabs.sectionTimeline")} flush>
        <DataTable
          columns={[
            {
              key: "action",
              label: t("workbench.detailTabs.timelineAction"),
              mono: true,
            },
            {
              key: "fromStatus",
              label: t("workbench.detailTabs.timelineFrom"),
              render: (row) => statusWordOf(t, row.fromStatus) || "—",
            },
            {
              key: "toStatus",
              label: t("workbench.detailTabs.timelineTo"),
              render: (row) => <Tag tone="primary">{statusWordOf(t, row.toStatus)}</Tag>,
            },
            {
              key: "actorName",
              label: t("workbench.detailTabs.timelineActor"),
              render: (row) => row.actorName ?? row.actor,
            },
            {
              key: "occurredAt",
              label: t("workbench.detailTabs.timelineAt"),
              align: "right",
              render: (row) => fmtDateTime(row.occurredAt),
            },
            { key: "reason", label: t("workbench.detailTabs.timelineReason") },
          ]}
          rows={transitionRows}
          rowKey={(row) => String(row.seq)}
          loading={transitions.isPending}
          empty={t("workbench.detailTabs.transitionsEmpty")}
          ariaLabel={t("workbench.detailTabs.sectionTimeline")}
        />
      </Panel>
      <Panel title={t("workbench.detailTabs.sectionGates")} flush>
        <DataTable
          columns={[
            {
              key: "gate",
              label: t("workbench.detailTabs.gateColId"),
              render: (row) => gateWordOf(t, row.gate),
            },
            { key: "defKey", label: t("workbench.detailTabs.gateColDef"), mono: true },
            {
              key: "status",
              label: t("workbench.detailTabs.gateColStatus"),
              render: (row: GateView) => (
                <Tag
                  tone={
                    row.status === "APPROVED"
                      ? "success"
                      : row.status === "REJECTED"
                        ? "danger"
                        : row.status === "IN_FLIGHT"
                          ? "primary"
                          : "muted"
                  }
                >
                  {gateWordOf(t, row.status)}
                </Tag>
              ),
            },
            {
              key: "decidedBy",
              label: t("workbench.detailTabs.gateColDecidedBy"),
              render: (row) => row.decidedBy ?? undefined,
            },
            {
              key: "decidedAt",
              label: t("workbench.detailTabs.gateColDecidedAt"),
              align: "right",
              render: (row) => fmtDateTime(row.decidedAt),
            },
            { key: "comment", label: t("workbench.detailTabs.gateColComment") },
          ]}
          rows={gateRows}
          rowKey={(row) => row.gateId}
          loading={gates.isPending}
          empty={t("workbench.detailTabs.gatesEmpty")}
          ariaLabel={t("workbench.detailTabs.sectionGates")}
        />
      </Panel>
    </div>
  );
}
