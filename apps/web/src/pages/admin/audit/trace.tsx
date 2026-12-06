// 单据轨迹页（/admin/audit/traces/$traceId——按 traceId 聚合时间线：GET /audit/trace-logs/
// {traceId} 时间正序不截断；时间线视觉 = 左侧竖线 + 圆点 + 时间 muted + 文案（照设计稿
// proposal.css .timeline/.tl-* 段形态）；行点击进日志详情。路径参数 = traceId（路由
// /admin/audit/traces/$traceId 随 C1 接线）。
import { Empty, ListRow, PageHeader, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { errText, useTraceLogs } from "./api";
import type { OperationLog } from "./api-types";
import { ensureAuditStrings } from "./strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    padding: 16,
  },
  // 时间线（左侧竖线 + 圆点——proposal.css .timeline/.tl-* 形态）
  timeline: { display: "grid", gap: 10 },
  tlItem: {
    display: "grid",
    gap: 10,
    gridTemplateColumns: "8px minmax(0, 1fr)",
    position: "relative",
  },
  tlRail: { alignItems: "stretch", display: "flex", flexDirection: "column" },
  tlDot: {
    backgroundColor: "var(--kx-primary)",
    borderRadius: "50%",
    flexShrink: 0,
    height: 7,
    marginTop: 5,
    width: 7,
  },
  tlLine: {
    backgroundColor: "var(--kx-border)",
    flex: 1,
    marginTop: 2,
    width: 1,
  },
  tlTime: { color: "var(--kx-fg-muted)", fontSize: 12 },
  tlText: { alignItems: "center", display: "flex", fontSize: 12.5, gap: 8, flexWrap: "wrap" },
  tlMeta: { color: "var(--kx-fg-muted)", fontSize: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  errorRow: {
    backgroundColor: "color-mix(in srgb, var(--kx-danger) 8%, transparent)",
    borderRadius: 8,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  failDot: { backgroundColor: "var(--kx-danger)" },
});

export function AuditTracePage() {
  ensureAuditStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const params = useParams({ strict: false }) as Record<string, string | undefined>;
  const traceId = params.traceId ?? "";
  const logsQuery = useTraceLogs(traceId !== "" ? traceId : null);

  const logs = [...(logsQuery.data ?? [])].sort((a, b) =>
    a.createdAt < b.createdAt ? -1 : a.createdAt > b.createdAt ? 1 : a.id - b.id,
  );

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("page.admin.auditTrace")}
        badge={traceId}
        desc={t("audit.trace.count", { count: logs.length })}
        backLabel={t("audit.detail.backToList")}
        onBack={() => {
          void navigate({ to: "/admin/audit/op-logs" });
        }}
      />
      <div {...stylex.props(styles.card)}>
        {logsQuery.isPending ? (
          <span {...stylex.props(styles.muted)}>{t("audit.common.loading")}</span>
        ) : logsQuery.isError ? (
          <div role="alert" {...stylex.props(styles.errorRow)}>
            {t("audit.common.loadFailed", { message: errText(logsQuery.error) })}
          </div>
        ) : logs.length === 0 ? (
          <Empty text={t("audit.trace.empty")} />
        ) : (
          <div
            role="list"
            aria-label={t("page.admin.auditTrace")}
            {...stylex.props(styles.timeline)}
          >
            {logs.map((log, index) => (
              <TimelineItem
                key={`${log.id}-${log.createdAt}`}
                log={log}
                last={index === logs.length - 1}
                onOpen={() => {
                  void navigate({ to: `/admin/audit/op-logs/${log.id}` });
                }}
              />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

function TimelineItem({
  log,
  last,
  onOpen,
}: {
  log: OperationLog;
  last: boolean;
  onOpen: () => void;
}) {
  ensureAuditStrings();
  const { t } = useTranslation();
  return (
    <div role="listitem" {...stylex.props(styles.tlItem)}>
      <div {...stylex.props(styles.tlRail)}>
        <span {...stylex.props(styles.tlDot, log.opResult === "FAILURE" && styles.failDot)} />
        {!last && <span {...stylex.props(styles.tlLine)} />}
      </div>
      <ListRow
        onClick={onOpen}
        style={{ flexDirection: "column", gap: 2, padding: "4px 8px", alignItems: "stretch" }}
      >
        <span {...stylex.props(styles.tlTime)}>{fmtDateTime(log.createdAt)}</span>
        <span {...stylex.props(styles.tlText)}>
          {log.opType}
          <Tag tone={log.opResult === "SUCCESS" ? "success" : "danger"} dot>
            {t(`audit.opResult.${log.opResult}`)}
          </Tag>
        </span>
        <span {...stylex.props(styles.tlMeta)}>
          {`${log.actorName} · ${t(`audit.logType.${log.logType}`)}${log.businessKey !== null && log.businessKey !== undefined ? ` · ${log.businessKey}` : ""}`}
        </span>
        {log.opResult === "FAILURE" &&
          log.errorMessage !== null &&
          log.errorMessage !== undefined && (
            <span {...stylex.props(styles.tlMeta)}>{log.errorMessage}</span>
          )}
      </ListRow>
    </div>
  );
}

function fmtDateTime(value: string | null | undefined): string {
  if (value === null || value === undefined || value === "") return "—";
  return value.slice(0, 16).replace("T", " ");
}
