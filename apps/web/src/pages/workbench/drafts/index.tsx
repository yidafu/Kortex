// 草稿箱（路由布局方案 §4.1 / §5.1 模板 A / §6.1——W2 批整文件替换占位件）。
// 数据 = GET /form-data/drafts（发起人本人视角分页）；列 = 标题 / 表单 / 业务号 / 暂存时间；
// 行操作 = 继续填报（navigate 填报页——草稿恢复由 use-launch-session formKey 反查自动承接，
// launch-drafts-dialog 语义迁移）+ 删除（Dialog 确认——§7.7 禁原生 confirm）；分页进 URL。
// E2E 数据卫生：默认 isE2eName(title, formKey) 过滤，?showE2E=1 直载放行 + 页面切换。
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useSearch } from "@tanstack/react-router";
import {
  Button,
  DataTable,
  Dialog,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  ToolbarRow,
} from "@kortex/ui";
import { toast } from "@kortex/ui";
import { fmtCount, fmtDateTime, isE2eName } from "../../../lib/fmt";
import { deleteDraft, listDrafts } from "../runtime-client";
import type { DraftRow } from "../runtime-client";
import { ensureWorkbenchStrings } from "../strings";

const PAGE_SIZE_OPTIONS: readonly number[] = [20, 50, 100];

const styles = stylex.create({
  page: {
    display: "flex",
    flex: 1,
    flexDirection: "column",
    minWidth: 0,
  },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    minHeight: 0,
  },
  errorBar: {
    backgroundColor: "var(--kx-danger-soft)",
    borderRadius: 6,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    margin: "8px 14px 0",
    padding: "6px 10px",
  },
  pager: { padding: "10px 14px" },
});

export function WorkbenchDraftsPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const search = useSearch({ from: "/workbench/drafts" }) as {
    keyword?: string;
    page?: number;
    size?: number;
  };
  const page = search.page ?? 1;
  const size = search.size ?? 20;

  const [draft, setDraft] = useState(() => ({ keyword: search.keyword ?? "" }));
  const [showE2e, setShowE2e] = useState(
    () => new URLSearchParams(window.location.search).get("showE2E") === "1",
  );
  const [pendingDelete, setPendingDelete] = useState<DraftRow | null>(null);

  const list = useQuery({
    queryKey: ["order-drafts", "list", page, size],
    queryFn: () => listDrafts({ page, size }),
    retry: false,
    placeholderData: keepPreviousData,
  });

  const remove = useMutation({
    mutationFn: (draftId: string) => deleteDraft(draftId),
    onSuccess: () => {
      toast(t("workbench.drafts.deleteOk"), "success");
      setPendingDelete(null);
      void queryClient.invalidateQueries({ queryKey: ["order-drafts"] });
    },
    onError: (err: unknown) => {
      toast(
        t("workbench.drafts.deleteFailed", {
          message: err instanceof Error ? err.message : String(err),
        }),
        "danger",
      );
    },
  });

  const rows = list.data?.items ?? [];
  const total = list.data?.total ?? 0;
  // 契约缺口：GET /form-data/drafts 无 keyword 服务端参数——关键词过滤客户端降级（当前页内）
  const keywordLower = (search.keyword ?? "").trim().toLowerCase();
  const filtered = rows
    .filter((row) => showE2e || !isE2eName(row.title, row.formKey))
    .filter(
      (row) =>
        keywordLower === "" ||
        (row.title ?? "").toLowerCase().includes(keywordLower) ||
        row.formKey.toLowerCase().includes(keywordLower),
    );
  const hasFilters = search.keyword !== undefined;

  const patchSearch = (patch: { page?: number; size?: number; keyword?: string }) => {
    void navigate({
      to: "/workbench/drafts",
      search: (prev: typeof search) => ({ ...prev, ...patch }),
    });
  };
  const applyFilters = () => {
    patchSearch({
      keyword: draft.keyword.trim() === "" ? undefined : draft.keyword.trim(),
      page: 1,
    });
  };
  const resetFilters = () => {
    setDraft({ keyword: "" });
    patchSearch({ keyword: undefined, page: 1 });
  };

  const resume = (row: DraftRow) => {
    // 恢复语义 = 进填报页并直指该草稿（draftId 经 search 传递；缺省才回落 formKey 单条反查）
    void navigate({
      to: "/workbench/orders/new/$formKey",
      params: { formKey: row.formKey },
      search: { draftId: row.draftId },
    });
  };

  const columns = [
    {
      key: "title",
      label: t("workbench.drafts.colTitle"),
      render: (row: DraftRow) => row.title ?? row.formKey,
    },
    { key: "formKey", label: t("workbench.drafts.colForm"), mono: true },
    // 契约缺口：DraftRow 未携业务号（草稿先于发号语义）——列位保留渲染「—」（报告登记）
    { key: "businessKey", label: t("workbench.drafts.colBusinessKey"), mono: true },
    {
      key: "updatedAt",
      label: t("workbench.drafts.colUpdatedAt"),
      align: "right" as const,
      render: (row: DraftRow) => fmtDateTime(row.updatedAt),
    },
  ];

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("workbench.drafts.title")}
        desc={t("workbench.drafts.descTotal", { total: fmtCount(total) })}
      />
      <FilterBar onQuery={applyFilters} onReset={resetFilters}>
        <FilterField label={t("workbench.drafts.filterKeyword")}>
          <Input
            value={draft.keyword}
            onChange={(value) => setDraft((prev) => ({ ...prev, keyword: value }))}
            size="sm"
            placeholder={t("workbench.drafts.filterKeywordPlaceholder")}
            ariaLabel={t("workbench.drafts.filterKeyword")}
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(styles.card)}>
        <ToolbarRow
          right={
            <Button size="sm" variant="ghost" onClick={() => setShowE2e((prev) => !prev)}>
              {showE2e ? t("workbench.list.hideE2e") : t("workbench.list.showE2e")}
            </Button>
          }
        />
        {list.isError ? (
          <div role="alert" {...stylex.props(styles.errorBar)}>
            {t("workbench.drafts.loadFailed", {
              message: list.error instanceof Error ? list.error.message : String(list.error),
            })}
          </div>
        ) : null}
        <DataTable
          columns={columns}
          rows={filtered}
          rowKey={(row) => row.draftId}
          loading={list.isPending}
          ariaLabel={t("workbench.drafts.title")}
          empty={hasFilters ? t("workbench.drafts.emptyFiltered") : t("workbench.drafts.empty")}
          emptyAction={
            hasFilters ? (
              <Button size="sm" variant="secondary" onClick={resetFilters}>
                {t("workbench.list.clearFilters")}
              </Button>
            ) : (
              <Button
                size="sm"
                variant="primary"
                onClick={() => void navigate({ to: "/workbench/orders/new" })}
              >
                {t("workbench.list.create")}
              </Button>
            )
          }
          rowActions={(row) => (
            <>
              <Button size="sm" variant="primary" onClick={() => resume(row)}>
                {t("workbench.drafts.actResume")}
              </Button>
              <Button
                size="sm"
                variant="ghost"
                disabled={remove.isPending}
                onClick={() => setPendingDelete(row)}
              >
                {t("workbench.drafts.actDelete")}
              </Button>
            </>
          )}
          actionsLabel={t("workbench.dataQuery.colActions")}
        />
        <div {...stylex.props(styles.pager)}>
          <Pagination
            page={page}
            pageSize={size}
            total={total}
            pageSizeOptions={PAGE_SIZE_OPTIONS}
            onChange={(nextPage, nextSize) => patchSearch({ page: nextPage, size: nextSize })}
            ariaLabel={t("workbench.drafts.title")}
          />
        </div>
      </div>
      <Dialog
        open={pendingDelete !== null}
        onOpenChange={(open) => {
          if (!open) setPendingDelete(null);
        }}
        title={t("workbench.drafts.deleteTitle")}
        footer={
          <>
            <Button variant="secondary" onClick={() => setPendingDelete(null)}>
              {t("workbench.todoDetail.dialogCancel")}
            </Button>
            <Button
              variant="danger"
              disabled={remove.isPending}
              onClick={() => {
                if (pendingDelete !== null) remove.mutate(pendingDelete.draftId);
              }}
            >
              {t("workbench.drafts.actDelete")}
            </Button>
          </>
        }
      >
        {t("workbench.drafts.deleteConfirm")}
      </Dialog>
    </div>
  );
}
