// 工单列表页（路由布局方案 §4.1 / §5.1 模板 A / §6.1——W2 批整文件替换占位件）。
// 谓词页签（全部/待我处理/我经手/我发起/超期）= 筛选谓词不是路由，进 URL（search.predicate）；
// 关键词/类型/状态 FilterBar，页码/页大小进 URL（listSearch 已注册位）。
// 参数下推对照 listFormData 契约：MINE → handlerActor=当前操作人；HANDLED → scope=HANDLED（人员办理
// 台账，含已转出/已办结）；INITIATED → startedBy=mine；OVERDUE → deadlineFilter=OVERDUE；类型筛选
// 暂以 listSearch.tab 位承载（validateSearch 冻结，增设 typeCode 位随主会话接线——见 W2 批报告契约缺口节）。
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
  Select,
  Tabs,
  Tag,
  ToolbarRow,
} from "@kortex/ui";
import { fmtCount, fmtDateTime, isE2eName } from "../../../lib/fmt";
import { currentActorId, listOrders } from "../runtime-client";
import type { FormDataListEntry, WorkOrderStatus } from "../runtime-client";
import { ensureWorkbenchStrings } from "../strings";
import {
  listMarkToneOf,
  listMarkWordOf,
  statusToneOf,
  statusWordOf,
} from "./$businessKey/detail-model";

type OrderPredicate = "ALL" | "MINE" | "HANDLED" | "INITIATED" | "OVERDUE";

const STATUSES: readonly WorkOrderStatus[] = [
  "PENDING_APPROVAL",
  "PENDING_DISPATCH",
  "PENDING_ACCEPT",
  "PROCESSING",
  "CLOSED",
  "CANCELLED",
];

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
  deadlineCell: { alignItems: "center", display: "flex", gap: 6 },
});

/** 六态白名单（URL 值不可信——非法值静默丢弃不发请求） */
function statusParamOf(raw: string | undefined): WorkOrderStatus | undefined {
  return STATUSES.find((status) => status === raw);
}

function predicateParamOf(raw: string | undefined): OrderPredicate {
  return raw === "MINE" || raw === "HANDLED" || raw === "INITIATED" || raw === "OVERDUE"
    ? raw
    : "ALL";
}

export function WorkbenchOrdersListPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const search = useSearch({ from: "/workbench/orders" }) as {
    keyword?: string;
    status?: string;
    tab?: string;
    predicate?: string;
    page?: number;
    size?: number;
  };
  const page = search.page ?? 1;
  const size = search.size ?? 20;
  const predicate = predicateParamOf(search.predicate);
  const status = statusParamOf(search.status);
  const typeCode = search.tab; // 类型筛选值（listSearch.tab 位承载——报告登记的临时通道）

  // 筛选草稿（编辑态不触发请求；查询事件统一收口进 URL——§3.4）
  const [draft, setDraft] = useState(() => ({
    keyword: search.keyword ?? "",
    typeCode: search.tab ?? "",
    status: search.status ?? "",
  }));
  // E2E 数据卫生开关（validateSearch 无此位——仅初始 URL 直载读取 + 页面级切换）
  const [showE2e, setShowE2e] = useState(
    () => new URLSearchParams(window.location.search).get("showE2E") === "1",
  );

  const list = useQuery({
    queryKey: [
      "order-list",
      predicate,
      search.keyword ?? "",
      status ?? "",
      typeCode ?? "",
      page,
      size,
    ],
    queryFn: () =>
      listOrders({
        page,
        size,
        ...(search.keyword ? { keyword: search.keyword } : {}),
        ...(status ? { docStatus: status } : {}),
        ...(typeCode ? { woTypeCode: typeCode } : {}),
        ...(predicate === "MINE" ? { handlerActor: currentActorId() } : {}),
        ...(predicate === "HANDLED" ? { scope: "HANDLED" as const } : {}),
        ...(predicate === "INITIATED" ? { startedBy: "mine" as const } : {}),
        ...(predicate === "OVERDUE" ? { deadlineFilter: "OVERDUE" as const } : {}),
      }),
    retry: false,
    placeholderData: keepPreviousData,
  });

  const rows = list.data?.items ?? [];
  const total = list.data?.total ?? 0;
  const filtered = !showE2e
    ? rows.filter((row) => !isE2eName(row.businessKey, row.title, row.formKey))
    : rows;
  const hasFilters =
    predicate !== "ALL" ||
    search.keyword !== undefined ||
    status !== undefined ||
    typeCode !== undefined;

  const patchSearch = (patch: { predicate?: OrderPredicate; page?: number; size?: number }) => {
    void navigate({
      to: "/workbench/orders",
      search: (prev: typeof search) => ({ ...prev, ...patch }),
    });
  };

  const applyFilters = () => {
    void navigate({
      to: "/workbench/orders",
      search: (prev: typeof search) => ({
        ...prev,
        keyword: draft.keyword.trim() === "" ? undefined : draft.keyword.trim(),
        tab: draft.typeCode.trim() === "" ? undefined : draft.typeCode.trim(),
        status: statusParamOf(draft.status || undefined),
        page: 1,
      }),
    });
  };

  const resetFilters = () => {
    setDraft({ keyword: "", typeCode: "", status: "" });
    void navigate({
      to: "/workbench/orders",
      search: (prev: typeof search) => ({
        ...prev,
        keyword: undefined,
        tab: undefined,
        status: undefined,
        page: 1,
      }),
    });
  };

  const openDetail = (row: FormDataListEntry) => {
    void navigate({
      to: "/workbench/orders/$businessKey",
      params: { businessKey: row.businessKey },
    });
  };

  const columns = [
    { key: "businessKey", label: t("workbench.list.colBusinessKey"), mono: true },
    { key: "title", label: t("workbench.list.colTitle") },
    { key: "woTypeCode", label: t("workbench.list.colType") },
    {
      key: "status",
      label: t("workbench.list.colStatus"),
      render: (row: FormDataListEntry) => (
        <Tag tone={statusToneOf(row.status)}>{statusWordOf(t, row.status)}</Tag>
      ),
    },
    {
      key: "handlerActor",
      label: t("workbench.list.colHandler"),
      render: (row: FormDataListEntry) => row.handlerName ?? row.handlerActor,
    },
    {
      key: "deadlineAt",
      label: t("workbench.list.colDeadline"),
      render: (row: FormDataListEntry) => (
        <span {...stylex.props(styles.deadlineCell)}>
          {fmtDateTime(row.deadlineAt)}
          {row.deadlineMark !== undefined && row.deadlineMark !== "NONE" ? (
            <Tag tone={listMarkToneOf(row.deadlineMark)} dot>
              {listMarkWordOf(t, row.deadlineMark)}
            </Tag>
          ) : null}
        </span>
      ),
    },
    {
      key: "startedAt",
      label: t("workbench.list.colUpdatedAt"),
      align: "right" as const,
      render: (row: FormDataListEntry) => fmtDateTime(row.startedAt),
    },
  ];

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("workbench.list.title")}
        desc={t("workbench.list.descTotal", { total: fmtCount(total) })}
        actions={
          <Button variant="primary" onClick={() => void navigate({ to: "/workbench/orders/new" })}>
            {t("workbench.list.create")}
          </Button>
        }
      />
      <FilterBar onQuery={applyFilters} onReset={resetFilters}>
        <FilterField label={t("workbench.list.filterKeyword")}>
          <Input
            value={draft.keyword}
            onChange={(value) => setDraft((prev) => ({ ...prev, keyword: value }))}
            size="sm"
            placeholder={t("workbench.list.filterKeywordPlaceholder")}
            ariaLabel={t("workbench.list.filterKeyword")}
          />
        </FilterField>
        <FilterField label={t("workbench.list.filterType")}>
          <Input
            value={draft.typeCode}
            onChange={(value) => setDraft((prev) => ({ ...prev, typeCode: value }))}
            size="sm"
            placeholder={t("workbench.list.filterTypePlaceholder")}
            ariaLabel={t("workbench.list.filterType")}
          />
        </FilterField>
        <FilterField label={t("workbench.list.filterStatus")}>
          <Select
            value={draft.status}
            onChange={(value) => setDraft((prev) => ({ ...prev, status: value }))}
            size="sm"
            options={[
              { value: "", label: t("workbench.list.statusAll") },
              ...STATUSES.map((status) => ({
                value: status,
                label: statusWordOf(t, status),
              })),
            ]}
            ariaLabel={t("workbench.list.filterStatus")}
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(styles.card)}>
        <ToolbarRow
          left={
            <Tabs
              tabs={[
                { key: "ALL", label: t("workbench.list.tabAll") },
                { key: "MINE", label: t("workbench.list.tabMine") },
                { key: "HANDLED", label: t("workbench.list.tabHandled") },
                { key: "INITIATED", label: t("workbench.list.tabInitiated") },
                { key: "OVERDUE", label: t("workbench.list.tabOverdue") },
              ]}
              activeKey={predicate}
              onChange={(key) => patchSearch({ predicate: key as OrderPredicate, page: 1 })}
              ariaLabel={t("workbench.list.title")}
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
            {t("workbench.list.loadFailed", {
              message: list.error instanceof Error ? list.error.message : String(list.error),
            })}
            <Button size="sm" variant="ghost" onClick={() => void list.refetch()}>
              {t("workbench.list.retry")}
            </Button>
          </div>
        ) : null}
        <DataTable
          columns={columns}
          rows={filtered}
          rowKey={(row) => row.businessKey}
          loading={list.isPending}
          onRowClick={openDetail}
          ariaLabel={t("workbench.list.title")}
          empty={hasFilters ? t("workbench.list.emptyFiltered") : t("workbench.list.emptyAll")}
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
        />
        <div {...stylex.props(styles.pager)}>
          <Pagination
            page={page}
            pageSize={size}
            total={total}
            pageSizeOptions={PAGE_SIZE_OPTIONS}
            onChange={(nextPage, nextSize) => patchSearch({ page: nextPage, size: nextSize })}
            ariaLabel={t("workbench.list.title")}
          />
        </div>
      </div>
    </div>
  );
}
