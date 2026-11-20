import { Button, Empty, Pagination, Segmented, Select, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  errText,
  fetchJumpTarget,
  isNotFound,
  useNotificationMutations,
  useNotificationSummary,
  useNotifications,
} from "./api";
import type { Notification } from "./api-types";
import { CrumbBar } from "./crumb";
import { resolveJumpTarget } from "./jump";
import { pageStyles } from "./page-styles";
import { ensureMessagesStrings } from "./strings";

// 通知中心（/messages——我的站内信消费面：列表/分类汇总/已读回执/深链跳转；设计文档 §4.1）。
// 深链时序 = 点击 → jump-target 解析 → markNotificationRead 幂等已读 → 路由跳转；
// 解析失败降级通知中心内提示不崩（jump.ts resolveJumpTarget 纯函数分支）。
// 轮询免做——角标轮询在 AppShell（unread-count refetchInterval），本页靠操作后 invalidate 刷新。

const styles = stylex.create({
  unreadRow: {
    backgroundColor: "var(--kx-primary-soft)",
  },
  summaryLine: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
});

export function NotificationCenterPage() {
  ensureMessagesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [readStatus, setReadStatus] = useState<"" | "UNREAD" | "READ">("");
  const [eventType, setEventType] = useState("");
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [error, setError] = useState("");

  const summaryQuery = useNotificationSummary();
  const listQuery = useNotifications({ readStatus, eventType }, page, pageSize);
  const { markRead, batchRead, readAll } = useNotificationMutations();

  const rows = listQuery.data?.items ?? [];
  const total = listQuery.data?.total ?? 0;
  const summary = summaryQuery.data;
  const unreadVisible = rows.filter((row) => row.readStatus === "UNREAD").map((row) => row.id);

  async function openNotification(row: Notification): Promise<void> {
    setError("");
    let target;
    try {
      target = await fetchJumpTarget(row.id);
    } catch (e) {
      toast(
        isNotFound(e)
          ? t("messages.center.jump404")
          : t("messages.center.jumpFailed", { message: errText(e) }),
      );
      return;
    }
    const route = resolveJumpTarget(target);
    if (route.kind === "invalid") {
      toast(
        t(`messages.center.${route.reason}`, {
          taskId: route.taskId ?? "—",
          targetType: target.targetType,
        }),
      );
      return;
    }
    // 已读标记幂等（重复已读返回 false 不判错；失败不阻断跳转——回执可重放）
    try {
      await markRead.mutateAsync(row.id);
    } catch {
      // 回执失败仅静默——深链语义优先
    }
    if (route.kind === "order-detail") {
      await navigate({
        to: "/workbench/orders/$businessKey",
        params: { businessKey: route.businessKey },
      });
      return;
    }
    if (route.kind === "launch") {
      await navigate({ to: "/workbench/launch" });
      return;
    }
    await navigate({ href: route.path });
  }

  async function markOne(row: Notification): Promise<void> {
    setError("");
    try {
      await markRead.mutateAsync(row.id);
    } catch (e) {
      setError(errText(e));
    }
  }

  async function readVisibleUnread(): Promise<void> {
    setError("");
    try {
      const result = await batchRead.mutateAsync(unreadVisible);
      toast(t("messages.center.batchReadDone", { count: result.updated }));
    } catch (e) {
      setError(errText(e));
    }
  }

  async function readEverything(): Promise<void> {
    setError("");
    try {
      const result = await readAll.mutateAsync();
      toast(t("messages.center.readAllDone", { count: result.updated }));
    } catch (e) {
      setError(errText(e));
    }
  }

  function markSingleDone(row: Notification): void {
    toast(
      t("messages.center.readDone", { updated: row.readStatus === "UNREAD" ? "推进" : "幂等" }),
    );
  }

  return (
    <div {...stylex.props(pageStyles.page)}>
      <CrumbBar segment={t("messages.center.crumb")} current={t("messages.center.title")} />
      <div {...stylex.props(pageStyles.panel)}>
        <div {...stylex.props(pageStyles.inner)}>
          {summary !== undefined && (
            <div {...stylex.props(styles.summaryLine, pageStyles.toolrow)}>
              <Tag tone={summary.unread > 0 ? "primary" : "muted"} dot>
                {t("messages.center.summaryTotal", {
                  total: summary.total,
                  unread: summary.unread,
                })}
              </Tag>
              {summary.groups.map((group) => (
                <Tag key={group.eventType} tone={group.unread > 0 ? "violet" : "muted"}>
                  <span {...stylex.props(pageStyles.mono)}>
                    {`${group.eventType} · ${group.unread}/${group.total}`}
                  </span>
                </Tag>
              ))}
            </div>
          )}
          <div {...stylex.props(pageStyles.toolrow)}>
            <Segmented
              ariaLabel={t("messages.center.filterReadStatus")}
              size="sm"
              value={readStatus}
              onChange={(value) => {
                setReadStatus(value as "" | "UNREAD" | "READ");
                setPage(1);
              }}
              options={[
                { value: "", label: t("messages.common.all") },
                { value: "UNREAD", label: t("messages.center.unreadTag") },
                { value: "READ", label: t("messages.center.readTag") },
              ]}
            />
            <Select
              value={eventType}
              onChange={(value) => {
                setEventType(value);
                setPage(1);
              }}
              options={(summary?.groups ?? []).map((group) => ({
                value: group.eventType,
                label: group.eventType,
              }))}
              ariaLabel={t("messages.center.filterEvent")}
              placeholder={t("messages.center.filterEvent")}
              size="sm"
            />
            <Button
              size="sm"
              variant="secondary"
              disabled={unreadVisible.length === 0 || batchRead.isPending}
              onClick={() => void readVisibleUnread()}
            >
              {t("messages.center.batchRead", { count: unreadVisible.length })}
            </Button>
            <Button
              size="sm"
              variant="secondary"
              disabled={readAll.isPending}
              onClick={() => void readEverything()}
            >
              {t("messages.center.markAllRead")}
            </Button>
          </div>
          <div {...stylex.props(pageStyles.block)}>
            {listQuery.isPending ? (
              <span {...stylex.props(pageStyles.empty)}>{t("messages.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("messages.center.empty")} />
            ) : (
              <table {...stylex.props(pageStyles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.center.title")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.eventCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>businessKey</th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.timeCol")}</th>
                    <th {...stylex.props(pageStyles.colsTh)}>
                      {t("messages.center.filterReadStatus")}
                    </th>
                    <th {...stylex.props(pageStyles.colsTh)}>{t("messages.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((row: Notification) => (
                    <tr
                      key={row.id}
                      {...stylex.props(row.readStatus === "UNREAD" ? styles.unreadRow : null)}
                    >
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.nameCell)}>
                        {row.title}
                        <div {...stylex.props(pageStyles.muted)}>{row.content}</div>
                        {row.sourceLink !== null && row.sourceLink !== undefined && (
                          <div {...stylex.props(pageStyles.muted, pageStyles.mono)}>
                            {t("messages.center.sourceLinkNote", { link: row.sourceLink })}
                          </div>
                        )}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>{row.eventType}</td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.mono)}>
                        {row.businessKey ?? "—"}
                      </td>
                      <td {...stylex.props(pageStyles.colsTd, pageStyles.muted)}>
                        {row.createTime}
                      </td>
                      <td>
                        <Tag tone={row.readStatus === "UNREAD" ? "primary" : "muted"} dot>
                          {t(
                            row.readStatus === "UNREAD"
                              ? "messages.center.unreadTag"
                              : "messages.center.readTag",
                          )}
                        </Tag>
                      </td>
                      <td>
                        <div {...stylex.props(pageStyles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => void openNotification(row)}
                          >
                            {t("messages.center.open")}
                          </Button>
                          {row.readStatus === "UNREAD" && (
                            <Button
                              size="sm"
                              variant="secondary"
                              disabled={markRead.isPending}
                              onClick={() => {
                                void markOne(row).then(() => markSingleDone(row));
                              }}
                            >
                              {t("messages.center.markRead")}
                            </Button>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
          <Pagination
            ariaLabel={t("messages.center.title")}
            page={page}
            pageSize={pageSize}
            total={total}
            onChange={(nextPage, nextSize) => {
              setPage(nextPage);
              setPageSize(nextSize);
            }}
          />
          {error !== "" && (
            <div {...stylex.props(pageStyles.error)} role="alert">
              {error}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
