import { Button, Empty, PageHeader, Table, TBody, Td, Th, THead, Tr } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { errText, useMessageStats } from "./api";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 通知统计页（/admin/messages/stats——stats/summary 11 字段口径直读：KPI 条 + 发件箱状态分布 +
// 今日按渠道发送分布）。看板聚合形态随管理端 D24 归栏扩展。

export function MessageStatsPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const statsQuery = useMessageStats();
  const stats = statsQuery.data;

  return (
    <div {...stylex.props(pageStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.messages.stats")}
        desc={t("messages.stats.note")}
        actions={
          <Button size="sm" variant="secondary" onClick={() => void statsQuery.refetch()}>
            {t("messages.stats.refresh")}
          </Button>
        }
      />
      <div {...stylex.props(pageStyles.content)}>
        <div>
          {statsQuery.isError ? (
            <div {...stylex.props(pageStyles.error)} role="alert">
              {t("messages.common.loadFailed", { message: errText(statsQuery.error) })}
            </div>
          ) : stats === undefined ? (
            <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
          ) : (
            <div {...stylex.props(pageStyles.stack)}>
              <div {...stylex.props(pageStyles.kpiRow)}>
                <StatCard label={t("messages.stats.kpiTotal")} value={stats.total} />
                <StatCard label={t("messages.stats.kpiPending")} value={stats.pending} />
                <StatCard label={t("messages.stats.kpiSending")} value={stats.sending} />
                <StatCard label={t("messages.stats.kpiRetrying")} value={stats.retrying} />
                <StatCard label={t("messages.stats.kpiSent24h")} value={stats.sentLast24h} />
                <StatCard label={t("messages.stats.kpiSentToday")} value={stats.sentToday} />
                <StatCard label={t("messages.stats.kpiDead")} value={stats.dead} />
                <StatCard
                  label={t("messages.stats.kpiDeadUnhandled")}
                  value={stats.deadUnhandled}
                />
                <StatCard label={t("messages.stats.kpiMerged")} value={stats.mergedLast24h} />
                <StatCard
                  label={t("messages.stats.kpiSuccessRate")}
                  value={
                    stats.successRate24h === null || stats.successRate24h === undefined
                      ? t("messages.stats.successRateNone")
                      : `${(stats.successRate24h * 100).toFixed(1)}%`
                  }
                />
              </div>
              <div {...stylex.props(pageStyles.block)}>
                <span {...stylex.props(pageStyles.sectionTitle)}>
                  {t("messages.stats.distributionTitle")}
                </span>
                {Object.keys(stats.sentTodayByChannel).length === 0 ? (
                  <Empty text={t("messages.stats.distributionEmpty")} />
                ) : (
                  <Table>
                    <THead>
                      <Tr>
                        <Th>{t("messages.common.channelCol")}</Th>
                        <Th>{t("messages.stats.kpiSentToday")}</Th>
                      </Tr>
                    </THead>
                    <TBody>
                      {Object.entries(stats.sentTodayByChannel).map(([channel, count]) => (
                        <Tr key={channel}>
                          <Td mono>{channel}</Td>
                          <Td>{count}</Td>
                        </Tr>
                      ))}
                    </TBody>
                  </Table>
                )}
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

function StatCard({ label, value }: { label: string; value: string | number }) {
  ensureMessagesStrings();
  return (
    <div {...stylex.props(pageStyles.kpiCard)}>
      <span {...stylex.props(pageStyles.kpiLabel)}>{label}</span>
      <span {...stylex.props(pageStyles.kpiValue)}>{value}</span>
    </div>
  );
}
