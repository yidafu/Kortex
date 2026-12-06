// 工单详情 · 数据版本页签（路由布局方案 §4.1——GET /form-data/{businessKey}/versions
// 版本元数据列表（docVersion 升序；未知单据空数组不 404）。
// 子路由组件由主会话接线（C1）：/workbench/orders/$businessKey/versions。
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { ensureWorkbenchStrings } from "../../strings";
import { DataTable, Panel } from "@kortex/ui";
import { fmtDateTime } from "../../../../lib/fmt";
import { listOrderVersions } from "../../runtime-client";

const styles = stylex.create({
  stack: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
});

export function OrderVersionsTab({ businessKey }: { businessKey: string }) {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const versions = useQuery({
    queryKey: ["order-versions", businessKey],
    queryFn: () => listOrderVersions(businessKey),
    retry: false,
  });

  return (
    <div {...stylex.props(styles.stack)}>
      <Panel title={t("workbench.detailTabs.versions")} flush>
        <DataTable
          columns={[
            {
              key: "docVersion",
              label: t("workbench.detailTabs.versionColNo"),
              mono: true,
              render: (row) => `v${row.docVersion}`,
            },
            { key: "reason", label: t("workbench.detailTabs.versionColReason") },
            { key: "createdBy", label: t("workbench.detailTabs.versionColBy") },
            {
              key: "createdAt",
              label: t("workbench.detailTabs.versionColAt"),
              align: "right",
              render: (row) => fmtDateTime(row.createdAt),
            },
          ]}
          rows={versions.data ?? []}
          rowKey={(row) => String(row.docVersion)}
          loading={versions.isPending}
          empty={t("workbench.detailTabs.versionsEmpty")}
          ariaLabel={t("workbench.detailTabs.versions")}
        />
      </Panel>
    </div>
  );
}
