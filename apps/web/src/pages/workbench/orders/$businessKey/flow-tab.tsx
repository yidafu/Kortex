// 工单详情 · 流程轨迹页签（路由布局方案 §4.1——flow 段实例摘要 + 活动轨迹简表（节点/状态/
// 办理人）。flow 段 null / hasFlow=false → 空态卡（§2-4-1 段省略语义）。
// 子路由组件由主会话接线（C1）：/workbench/orders/$businessKey/flow。
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { ensureWorkbenchStrings } from "../../strings";
import { Empty, Panel, Table, TBody, Td, Th, THead, Tr, Tag } from "@kortex/ui";
import { useOrderDetail } from "./form-tab";
import { flowPresentable } from "./detail-model";

const styles = stylex.create({
  stack: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  grid: { display: "flex", flexDirection: "column", gap: 6 },
  row: { alignItems: "baseline", display: "flex", gap: 12 },
  label: { color: "var(--kx-fg-muted)", flexShrink: 0, fontSize: 12, width: 96 },
  value: { color: "var(--kx-fg)", fontSize: 12.5, minWidth: 0, overflowWrap: "anywhere" },
});

export function OrderFlowTab({ businessKey }: { businessKey: string }) {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const detail = useOrderDetail(businessKey);
  const data = detail.data;
  const flowOk = flowPresentable(data?.flow);

  return (
    <div {...stylex.props(styles.stack)}>
      <Panel
        title={t("workbench.detailTabs.flowTabTitle")}
        hint={
          flowOk && data?.flow?.degraded === true ? (
            <Tag tone="warning">{t("workbench.orders.flowDegraded")}</Tag>
          ) : undefined
        }
      >
        {!flowOk ? (
          <Empty text={t("workbench.orders.flowUnavailable")} />
        ) : (
          <div {...stylex.props(styles.grid)}>
            <div {...stylex.props(styles.row)}>
              <span {...stylex.props(styles.label)}>{t("workbench.orders.flowInstanceState")}</span>
              <span {...stylex.props(styles.value)}>
                {`${data?.flow?.instanceState ?? "-"}${
                  data?.flow?.defName !== undefined ? ` · ${data.flow.defName}` : ""
                }`}
              </span>
            </div>
            <Table>
              <THead>
                <Tr>
                  <Th>{t("workbench.orders.flowColNode")}</Th>
                  <Th>{t("workbench.orders.flowColState")}</Th>
                  <Th>{t("workbench.orders.flowColAssignee")}</Th>
                </Tr>
              </THead>
              <TBody>
                {(data?.flow?.activities ?? []).map((activity, index) => (
                  <Tr key={`${activity.nodeName ?? ""}-${index}`}>
                    <Td>{activity.nodeName ?? "-"}</Td>
                    <Td>{activity.state ?? "-"}</Td>
                    <Td>{activity.assignee ?? "-"}</Td>
                  </Tr>
                ))}
              </TBody>
            </Table>
          </div>
        )}
      </Panel>
    </div>
  );
}
