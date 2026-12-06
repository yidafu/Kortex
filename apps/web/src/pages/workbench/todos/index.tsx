// 我的待办（路由布局方案 §4.1 / §5.1 模板 A / §6.1——W2 批整文件替换占位件）。
// 待办 / 已办分段 = URL search.tab（todo|done）；数据 = GET /flow/tasks/todo|done
// （X-Actor-Id 必携——todos/api.ts 单点）。列 = 任务名 / 工单号(mono) / 节点 / 发起人 /
// 到达时间 / 剩余时限（已办换完成时间 + 结论）；行点击进任务处理页；分页进 URL。
// E2E 数据卫生：默认 isE2eName(businessKey, businessTitle) 过滤，?showE2E=1 直载放行 + 页面切换。
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useSearch } from "@tanstack/react-router";
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  Segmented,
  Tag,
  ToolbarRow,
} from "@kortex/ui";
import { fmtCount, fmtDateTime, fmtRemaining, isE2eName } from "../../../lib/fmt";
import { listFlowTasks } from "./api";
import type { TaskSummary } from "./api";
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
    alignItems: "center",
    backgroundColor: "var(--kx-danger-soft)",
    borderRadius: 6,
    color: "var(--kx-danger)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    margin: "8px 14px 0",
    padding: "6px 10px",
  },
  pager: { padding: "10px 14px" },
  remainingCell: { alignItems: "center", display: "flex", gap: 6, justifyContent: "flex-end" },
});

type TaskTab = "todo" | "done";

function voteWordOf(t: (key: string) => string, vote: string | null | undefined): string {
  if (vote === "APPROVE") return t("workbench.todos.voteAPPROVE");
  if (vote === "REJECT") return t("workbench.todos.voteREJECT");
  return "";
}

function taskStateWordOf(t: (key: string) => string, state: string): string {
  if (state === "CREATED") return t("workbench.todos.stateCREATED");
  if (state === "CLAIMED") return t("workbench.todos.stateCLAIMED");
  if (state === "COMPLETED") return t("workbench.todos.stateCOMPLETED");
  return t("workbench.todos.stateCancelled");
}

export function WorkbenchTodosPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const search = useSearch({ from: "/workbench/todos" }) as {
    keyword?: string;
    tab?: string;
    page?: number;
    size?: number;
  };
  const tab: TaskTab = search.tab === "done" ? "done" : "todo";
  const page = search.page ?? 1;
  const size = search.size ?? 20;

  const [draft, setDraft] = useState(() => ({ keyword: search.keyword ?? "" }));
  const [showE2e, setShowE2e] = useState(
    () => new URLSearchParams(window.location.search).get("showE2E") === "1",
  );

  const list = useQuery({
    queryKey: ["flow-tasks", tab, search.keyword ?? "", page, size],
    queryFn: () => listFlowTasks(tab, { keyword: search.keyword, page, size }),
    retry: false,
    placeholderData: keepPreviousData,
  });

  const rows = list.data?.items ?? [];
  const total = list.data?.total ?? 0;
  const filtered = !showE2e
    ? rows.filter((row) => !isE2eName(row.businessKey, row.businessTitle ?? undefined))
    : rows;
  const hasFilters = search.keyword !== undefined;

  const patchSearch = (patch: {
    tab?: TaskTab;
    page?: number;
    size?: number;
    keyword?: string;
  }) => {
    void navigate({
      to: "/workbench/todos",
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

  const openTask = (row: TaskSummary) => {
    void navigate({ to: "/workbench/todos/$taskId", params: { taskId: row.taskId } });
  };

  const columns = [
    {
      key: "nodeName",
      label: t("workbench.todos.colTask"),
      render: (row: TaskSummary) => row.nodeName ?? row.nodeKey,
    },
    { key: "businessKey", label: t("workbench.todos.colBusinessKey"), mono: true },
    { key: "nodeKey", label: t("workbench.todos.colNode"), mono: true },
    // 契约缺口：TaskSummary 未携带发起人（主表 startedBy 未入 join 投影）——列位保留渲染「—」，
    // 待后端 TaskSummary 补 startedByName 后本列自动点亮（报告登记）
    { key: "startedBy", label: t("workbench.todos.colInitiator") },
    {
      key: "createdAt",
      label: t("workbench.todos.colArrived"),
      render: (row: TaskSummary) => fmtDateTime(row.createdAt),
    },
    tab === "todo"
      ? {
          key: "businessDeadlineAt",
          label: t("workbench.todos.colRemaining"),
          align: "right" as const,
          render: (row: TaskSummary) => fmtRemaining(row.businessDeadlineAt ?? undefined),
        }
      : {
          key: "completeAt",
          label: t("workbench.todos.colDoneAt"),
          align: "right" as const,
          render: (row: TaskSummary) => fmtDateTime(row.completeAt),
        },
    tab === "todo"
      ? {
          key: "state",
          label: t("workbench.todos.colState"),
          render: (row: TaskSummary) => (
            <Tag tone={row.assignee == null ? "warning" : "primary"}>
              {taskStateWordOf(t, row.state)}
            </Tag>
          ),
        }
      : {
          key: "vote",
          label: t("workbench.todos.colVote"),
          render: (row: TaskSummary) => {
            const word = voteWordOf(t, row.vote);
            return word === "" ? (
              <span style={{ color: "var(--kx-fg-muted)" }}>—</span>
            ) : (
              <Tag tone={row.vote === "APPROVE" ? "success" : "danger"}>{word}</Tag>
            );
          },
        },
  ];

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("workbench.todos.title")}
        desc={t("workbench.todos.descTotal", { total: fmtCount(total) })}
      />
      <FilterBar onQuery={applyFilters} onReset={resetFilters}>
        <FilterField label={t("workbench.todos.filterKeyword")}>
          <Input
            value={draft.keyword}
            onChange={(value) => setDraft((prev) => ({ ...prev, keyword: value }))}
            size="sm"
            placeholder={t("workbench.todos.filterKeywordPlaceholder")}
            ariaLabel={t("workbench.todos.filterKeyword")}
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(styles.card)}>
        <ToolbarRow
          left={
            <Segmented<TaskTab>
              value={tab}
              onChange={(value) =>
                patchSearch({ tab: value === "todo" ? undefined : value, page: 1 })
              }
              options={[
                { value: "todo", label: t("workbench.todos.tabTodo") },
                { value: "done", label: t("workbench.todos.tabDone") },
              ]}
              ariaLabel={t("workbench.todos.title")}
            />
          }
          right={
            <Button size="sm" variant="ghost" onClick={() => setShowE2e((prev) => !prev)}>
              {showE2e ? t("workbench.list.hideE2e") : t("workbench.list.showE2e")}
            </Button>
          }
        />
        {list.isError ? (
          <div role="alert" {...stylex.props(styles.errorBar)}>
            {t("workbench.todos.loadFailed", {
              message: list.error instanceof Error ? list.error.message : String(list.error),
            })}
            <Button size="sm" variant="ghost" onClick={() => void list.refetch()}>
              {t("workbench.todos.retry")}
            </Button>
          </div>
        ) : null}
        <DataTable
          columns={columns}
          rows={filtered}
          rowKey={(row) => row.taskId}
          loading={list.isPending}
          onRowClick={openTask}
          ariaLabel={t("workbench.todos.title")}
          empty={
            hasFilters
              ? t("workbench.todos.emptyFiltered")
              : tab === "todo"
                ? t("workbench.todos.emptyTodo")
                : t("workbench.todos.emptyDone")
          }
          emptyAction={
            hasFilters ? (
              <Button size="sm" variant="secondary" onClick={resetFilters}>
                {t("workbench.list.clearFilters")}
              </Button>
            ) : undefined
          }
        />
        <div {...stylex.props(styles.pager)}>
          <Pagination
            page={page}
            pageSize={size}
            total={total}
            pageSizeOptions={PAGE_SIZE_OPTIONS}
            onChange={(nextPage, nextSize) => patchSearch({ page: nextPage, size: nextSize })}
            ariaLabel={t("workbench.todos.title")}
          />
        </div>
      </div>
    </div>
  );
}
