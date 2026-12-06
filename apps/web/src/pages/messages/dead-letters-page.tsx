import { i18next } from "@kortex/i18n";
import {
  Button,
  DataTable,
  Dialog,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  RowActions,
  Select,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { fmtDateTime, isE2eName } from "../../lib/fmt";
import { errText, exportDeadLettersCsv, useDeadLetterMutations, useDeadLetters } from "./api";
import type { DeadLetter } from "./api-types";
import { ensureMessagesStrings } from "./strings";

// 死信管理页（/admin/messages/dead-letters——路由布局方案 §6.3 消息段：列表 + 重发/丢弃/导出；
// 2026-11-24 W5 批自 outbox 页迁出扩为整页，outbox 状态机视图退役 = 投递记录由审计页承载、
// 状态分布由统计页承载）。旧 /messages/outbox → 本页重定向已在路由表保留一个版本周期。
// 复用 messages/api.ts 客户端 hooks（useDeadLetters 固定 page 1 size 100——本页 URL page/size
// 对已取行切片分页，服务端分页挂账 api-client hook 形参化后收编；契约无 keyword 查询参数，
// 关键词为已取行本地过滤）。E2E 数据卫生：默认按 title/ruleKey/channelKey/recipientId 过滤。

const zhCN = {
  title: "死信",
  desc: "共 {{total}} 条",
  filterHandleStatus: "处置状态",
  filterKeyword: "关键词（主题 / 规则 / 渠道 / 接收人 / 业务号）",
  handleAll: "全部状态",
  colTitle: "主题",
  colChannel: "渠道",
  colRecipient: "目标",
  colReason: "失败原因",
  colStatus: "状态",
  colDeadAt: "死亡时刻",
  handleUNHANDLED: "未处置",
  handleRESENT: "已重发",
  handleDISCARDED: "已丢弃",
  handledBy: "处置人 {{by}} · {{time}}",
  retryNote: "重试 {{count}} 次后死亡",
  exportCsv: "导出 CSV",
  exportNote: "上限 10000 行如实截断，UTF-8 BOM Excel 兼容（text/csv 直下载非信封）",
  exportFailed: "导出失败：{{message}}",
  resend: "重发",
  discard: "丢弃",
  resendConfirm: "确认重发死信 #{{id}}？复位消息行 PENDING（retry_count 清零 + 立即重试）。",
  discardConfirm: "确认丢弃死信 #{{id}}？UNHANDLED → DISCARDED 不可逆。",
  resendOk: "死信已重发（复位消息行 {{messageId}}，unique_id 不变）",
  discardOk: "死信已丢弃（消息行保持 DEAD 审计链）",
  opFailed: "操作失败：{{message}}",
  empty: "无死信",
  emptyFiltered: "无匹配死信——调整筛选后重试",
  noOp: "—",
  messageIdSub: "消息 #{{id}} · {{uniqueId}}",
  e2eHidden: "已按测试数据卫生隐藏 {{count}} 条（?showE2E=1 放行）",
};

let registered = false;

/** 注册 deadLetters.* 键段（幂等布尔闸——随页面 lazy chunk 惰性注册，首包零增量） */
export function ensureDeadLettersStrings(): void {
  if (registered) return;
  registered = true;
  i18next.addResourceBundle("zh-CN", "translation", { deadLetters: zhCN }, true, true);
}

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    paddingBottom: 12,
  },
  titleCell: { display: "flex", flexDirection: "column", gap: 2 },
  titleText: { fontWeight: 500 },
  keyMuted: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  reasonCell: {
    color: "var(--kx-danger)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    maxWidth: 320,
    overflowWrap: "anywhere",
  },
  statusCell: { display: "flex", flexDirection: "column", gap: 2 },
  handledBy: { color: "var(--kx-fg-muted)", fontSize: 12 },
  errorRow: {
    backgroundColor: "color-mix(in srgb, var(--kx-danger) 8%, transparent)",
    borderRadius: 8,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    margin: "8px 14px 0",
    padding: "8px 12px",
  },
  hintRow: { color: "var(--kx-fg-muted)", fontSize: 12, padding: "8px 14px 0" },
  dialogFooter: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
  },
  confirmBody: { color: "var(--kx-fg)", fontSize: 13, lineHeight: 1.6 },
});

type HandleStatus = "" | "UNHANDLED" | "RESENT" | "DISCARDED";

const handleStatusOptions = [
  { value: "", label: "全部状态" },
  { value: "UNHANDLED", label: "未处置" },
  { value: "RESENT", label: "已重发" },
  { value: "DISCARDED", label: "已丢弃" },
];

function handleTone(status: DeadLetter["handleStatus"]): "danger" | "success" | "muted" {
  if (status === "UNHANDLED") return "danger";
  if (status === "RESENT") return "success";
  return "muted";
}

export function DeadLettersPage() {
  ensureMessagesStrings();
  ensureDeadLettersStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();

  // URL 状态（validateSearch listSearch：status/keyword/page/size——§3.4 筛选值进 URL）
  const search = useSearch({ strict: false }) as {
    status?: string;
    keyword?: string;
    page?: number;
    size?: number;
    showE2E?: string;
  };
  const showE2E = search.showE2E === "1";
  const urlStatus: HandleStatus =
    search.status === "UNHANDLED" || search.status === "RESENT" || search.status === "DISCARDED"
      ? search.status
      : "";
  const page = search.page !== undefined && search.page >= 1 ? search.page : 1;
  const pageSize =
    search.size !== undefined && search.size >= 1 && search.size <= 200 ? search.size : 20;

  // 筛选草稿态（查询/重置后才写 URL——FilterBar 行尾固定按钮语义）
  const [draftStatus, setDraftStatus] = useState<HandleStatus>(urlStatus);
  const [draftKeyword, setDraftKeyword] = useState(search.keyword ?? "");

  const deadQuery = useDeadLetters(urlStatus);
  const { resend, discard } = useDeadLetterMutations();

  const [confirmAction, setConfirmAction] = useState<{
    kind: "resend" | "discard";
    row: DeadLetter;
  } | null>(null);
  const [opError, setOpError] = useState("");

  const keyword = (search.keyword ?? "").trim().toLowerCase();
  const fetched = deadQuery.data?.items ?? [];
  // E2E 数据卫生 + 关键词本地过滤（逐渲染直接派生——契约无 keyword 查询参数，见文件头注记）
  const byE2E = showE2E
    ? fetched
    : fetched.filter((row) => !isE2eName(row.title, row.ruleKey, row.channelKey, row.recipientId));
  const filtered =
    keyword === ""
      ? byE2E
      : byE2E.filter((row) =>
          `${row.title}\n${row.ruleKey}\n${row.channelKey}\n${row.recipientId}\n${row.businessKey ?? ""}\n${row.uniqueId}`
            .toLowerCase()
            .includes(keyword),
        );

  const hiddenCount = fetched.length - filtered.length;
  const total = filtered.length;
  const totalPages = Math.max(1, Math.ceil(total / pageSize));
  const safePage = Math.min(page, totalPages);
  const rows = filtered.slice((safePage - 1) * pageSize, safePage * pageSize);

  const writeSearch = (next: {
    status?: HandleStatus;
    keyword?: string;
    page?: number;
    size?: number;
  }): void => {
    const merged = {
      status: next.status !== undefined ? next.status : urlStatus,
      keyword: next.keyword !== undefined ? next.keyword : (search.keyword ?? ""),
      page: next.page ?? page,
      size: next.size ?? pageSize,
    };
    void navigate({
      to: "/admin/messages/dead-letters",
      search: {
        ...(merged.status !== "" ? { status: merged.status } : {}),
        ...(merged.keyword !== "" ? { keyword: merged.keyword } : {}),
        ...(merged.page > 1 ? { page: merged.page } : {}),
        ...(merged.size !== 20 ? { size: merged.size } : {}),
      },
    });
  };

  const applyFilters = (): void => {
    writeSearch({ status: draftStatus, keyword: draftKeyword, page: 1 });
  };
  const resetFilters = (): void => {
    setDraftStatus("");
    setDraftKeyword("");
    writeSearch({ status: "", keyword: "", page: 1 });
  };

  const exportCsv = async (): Promise<void> => {
    setOpError("");
    try {
      const blob = await exportDeadLettersCsv(urlStatus);
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = "dead-letters.csv";
      anchor.click();
      URL.revokeObjectURL(url);
    } catch (e) {
      setOpError(t("deadLetters.exportFailed", { message: errText(e) }));
    }
  };

  const confirmRun = async (): Promise<void> => {
    if (confirmAction === null) return;
    setOpError("");
    try {
      if (confirmAction.kind === "resend") {
        const messageId = await resend.mutateAsync(confirmAction.row.id);
        toast(t("deadLetters.resendOk", { messageId }), "success");
      } else {
        await discard.mutateAsync(confirmAction.row.id);
        toast(t("deadLetters.discardOk"), "success");
      }
      setConfirmAction(null);
    } catch (e) {
      setOpError(t("deadLetters.opFailed", { message: errText(e) }));
      setConfirmAction(null);
    }
  };

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("nav.item.admin.messages.deadLetters")}
        desc={t("deadLetters.desc", { total })}
        actions={
          <Button size="md" variant="secondary" onClick={() => void exportCsv()}>
            {t("deadLetters.exportCsv")}
          </Button>
        }
      />
      <FilterBar
        onQuery={applyFilters}
        onReset={resetFilters}
        queryLabel={t("messages.common.query")}
        resetLabel={t("messages.common.reset")}
      >
        <FilterField label={t("deadLetters.filterHandleStatus")}>
          <Select
            value={draftStatus}
            onChange={(value) => setDraftStatus(value as HandleStatus)}
            options={handleStatusOptions}
            ariaLabel={t("deadLetters.filterHandleStatus")}
          />
        </FilterField>
        <FilterField label={t("deadLetters.filterKeyword")}>
          <Input
            value={draftKeyword}
            onChange={setDraftKeyword}
            ariaLabel={t("deadLetters.filterKeyword")}
            mono
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(styles.card)}>
        <DataTable<DeadLetter>
          ariaLabel={t("nav.item.admin.messages.deadLetters")}
          columns={[
            {
              key: "title",
              label: t("deadLetters.colTitle"),
              render: (row) => (
                <div {...stylex.props(styles.titleCell)}>
                  <span {...stylex.props(styles.titleText)}>{row.title}</span>
                  <span {...stylex.props(styles.keyMuted)}>
                    {t("deadLetters.messageIdSub", { id: row.messageId, uniqueId: row.uniqueId })}
                  </span>
                </div>
              ),
            },
            { key: "channelKey", label: t("deadLetters.colChannel"), mono: true },
            { key: "recipientId", label: t("deadLetters.colRecipient"), mono: true },
            {
              key: "failReason",
              label: t("deadLetters.colReason"),
              render: (row) => <span {...stylex.props(styles.reasonCell)}>{row.failReason}</span>,
            },
            {
              key: "handleStatus",
              label: t("deadLetters.colStatus"),
              render: (row) => (
                <div {...stylex.props(styles.statusCell)}>
                  <Tag tone={handleTone(row.handleStatus)} dot>
                    {t(`deadLetters.handle${row.handleStatus}`)}
                  </Tag>
                  <span {...stylex.props(styles.handledBy)}>
                    {t("deadLetters.retryNote", { count: row.retryCount })}
                  </span>
                  {row.handledBy !== null && row.handledBy !== undefined && (
                    <span {...stylex.props(styles.handledBy)}>
                      {t("deadLetters.handledBy", {
                        by: row.handledBy,
                        time: fmtDateTime(row.handleTime),
                      })}
                    </span>
                  )}
                </div>
              ),
            },
            {
              key: "deadAt",
              label: t("deadLetters.colDeadAt"),
              render: (row) => fmtDateTime(row.deadAt),
            },
          ]}
          rows={rows}
          rowKey={(row) => String(row.id)}
          loading={deadQuery.isPending}
          empty={
            keyword !== "" || urlStatus !== ""
              ? t("deadLetters.emptyFiltered")
              : t("deadLetters.empty")
          }
          rowActions={(row) =>
            row.handleStatus === "UNHANDLED" ? (
              <RowActions>
                <Button
                  size="sm"
                  variant="secondary"
                  disabled={resend.isPending || discard.isPending}
                  onClick={() => setConfirmAction({ kind: "resend", row })}
                >
                  {t("deadLetters.resend")}
                </Button>
                <Button
                  size="sm"
                  variant="secondary"
                  disabled={resend.isPending || discard.isPending}
                  onClick={() => setConfirmAction({ kind: "discard", row })}
                >
                  {t("deadLetters.discard")}
                </Button>
              </RowActions>
            ) : (
              <span {...stylex.props(styles.handledBy)}>{t("messages.common.none")}</span>
            )
          }
        />
        {hiddenCount > 0 && (
          <div {...stylex.props(styles.hintRow)}>
            {t("deadLetters.e2eHidden", { count: hiddenCount })}
          </div>
        )}
        {opError !== "" && (
          <div role="alert" {...stylex.props(styles.errorRow)}>
            {opError}
          </div>
        )}
        {deadQuery.isError && (
          <div role="alert" {...stylex.props(styles.errorRow)}>
            {t("messages.common.loadFailed", { message: errText(deadQuery.error) })}
          </div>
        )}
        <Pagination
          page={safePage}
          pageSize={pageSize}
          total={total}
          onChange={(nextPage, nextPageSize) => {
            writeSearch({ page: nextPage, size: nextPageSize });
          }}
          ariaLabel={t("nav.item.admin.messages.deadLetters")}
        />
      </div>
      {confirmAction !== null && (
        <Dialog
          open
          title={
            confirmAction.kind === "resend" ? t("deadLetters.resend") : t("deadLetters.discard")
          }
          hint={`#${confirmAction.row.id}`}
          width={460}
          onOpenChange={(open) => {
            if (!open) setConfirmAction(null);
          }}
          footer={
            <div {...stylex.props(styles.dialogFooter)}>
              <Button variant="secondary" onClick={() => setConfirmAction(null)}>
                {t("messages.common.cancel")}
              </Button>
              <Button
                variant={confirmAction.kind === "discard" ? "danger" : "primary"}
                disabled={resend.isPending || discard.isPending}
                onClick={() => void confirmRun()}
              >
                {t("messages.common.confirm")}
              </Button>
            </div>
          }
        >
          <div {...stylex.props(styles.confirmBody)}>
            {t(
              confirmAction.kind === "resend"
                ? "deadLetters.resendConfirm"
                : "deadLetters.discardConfirm",
              { id: confirmAction.row.id },
            )}
          </div>
        </Dialog>
      )}
    </div>
  );
}
