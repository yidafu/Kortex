import { Button, Empty } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { errText, useMessageStats } from "./api";
import { CrumbBar } from "./crumb";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 通知统计页（/messages/stats——stats/summary 11 字段口径直读：KPI 条 + 发件箱状态分布 +
// 今日按渠道发送分布）。看板聚合形态随管理端 D24 归栏扩展。

export function MessageStatsPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const statsQuery = useMessageStats();
  const stats = statsQuery.data;

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.stats.crumb")} current={t("messages.stats.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          <div {...stylex.props(pageStyles.toolrow)}>
            <Button size="sm" variant="secondary" onClick={() => void statsQuery.refetch()}>
              {t("messages.stats.refresh")}
            </Button>
            <span {...stylex.props(pageStyles.hint)}>{t("messages.stats.note")}</span>
          </div>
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
                  <table {...stylex.props(pageStyles.cols)}>
                    <thead>
                      <tr>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.common.channelCol")}
                        </th>
                        <th {...stylex.props(pageStyles.colsTh)}>
                          {t("messages.stats.kpiSentToday")}
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      {Object.entries(stats.sentTodayByChannel).map(([channel, count]) => (
                        <tr key={channel}>
                          <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>{channel}</td>
                          <td {...stylex.props(pageStyles.colsTd)}>{count}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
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
