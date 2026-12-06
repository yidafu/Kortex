// 流程定义清单页（P1 列表原型——路由布局方案 §4.2 新增页族；契约无创建端点 =
// 只读列表 + 「导入草稿」占位禁用并注明；设计动作深链 /design/processes/$defKey）。
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  KeyCap,
  PageHeader,
  Pagination,
  Panel,
  Select,
  Tag,
} from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useNavigate, useSearch } from "@tanstack/react-router";
// 路由 C1 接线在途（PENDING_ROUTES 白名单）——from 型 useSearch / to 型 navigate 不可用，
// 全走 strict:false 读 + href 写（接线后可收窄为 typed 形态）。
import * as stylex from "@stylexjs/stylex";
import { fmtDateTime, isE2eName } from "../../../lib/fmt";
import { useProcessDefinitions, type ProcessDefinition } from "./api";
import { ensureDesignStrings } from "../strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  tableCard: { borderRadius: 10, padding: 0 },
  paginationRow: { marginTop: 10, paddingInline: 14, paddingBottom: 12 },
});

/** 状态词表 → 中文 + Tag tone（§6 启停两轴 + 编辑中 muted；DELETED 弱化） */
function StatusTag({ status }: { status: string }) {
  const { t } = useTranslation();
  if (status === "PUBLISHED") {
    return (
      <Tag tone="primary" dot>
        {t("design.processes.statusPublished")}
      </Tag>
    );
  }
  if (status === "SUSPENDED") {
    return (
      <Tag tone="warning" dot>
        {t("design.processes.statusSuspended")}
      </Tag>
    );
  }
  if (status === "DELETED") {
    return <Tag tone="muted">{t("design.processes.statusDeleted")}</Tag>;
  }
  return <Tag tone="muted">{t("design.processes.statusEditing")}</Tag>;
}

export function ProcessDefinitionsListPage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  // URL 状态（§3.4）：listSearch 槽位读——status / keyword / page / size（strict:false——路由未接线）
  const search = useSearch({ strict: false }) as {
    keyword?: string;
    status?: string;
    page?: number;
    size?: number;
  };
  const status = search.status ?? "";
  const keyword = search.keyword ?? "";
  const page = search.page ?? 1;
  const pageSize = search.size ?? 20;
  const showE2E =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("showE2E") === "1";

  const [draftKeyword, setDraftKeyword] = useState(keyword);
  const [draftStatus, setDraftStatus] = useState(status);

  const setQuery = (patch: {
    keyword?: string;
    status?: string;
    page?: number;
    size?: number;
  }): void => {
    const merged = { keyword, status, page, size: pageSize, ...patch };
    const params = new URLSearchParams();
    if (merged.keyword !== "") params.set("keyword", merged.keyword);
    if (merged.status !== "") params.set("status", merged.status);
    if (merged.page !== 1) params.set("page", String(merged.page));
    if (merged.size !== 20) params.set("size", String(merged.size));
    const qs = params.toString();
    void navigate({ href: qs === "" ? "/design/processes" : `/design/processes?${qs}` });
  };

  const defsQuery = useProcessDefinitions(page, pageSize, status);
  const rows = (defsQuery.data?.items ?? []).filter((row) => {
    if (!showE2E && isE2eName(row.defKey, row.name)) return false;
    if (keyword !== "") {
      const text = keyword.trim().toLowerCase();
      const hit = row.defKey.toLowerCase().includes(text) || row.name.toLowerCase().includes(text);
      if (!hit) return false;
    }
    return true;
  });
  const total = defsQuery.data?.total ?? 0;
  const filtering = keyword !== "" || status !== "";

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("design.processes.title")}
        desc={t("design.processes.descOf", { total })}
        actions={
          <span title={t("design.processes.importDraftHint")}>
            <Button variant="primary" size="sm" disabled onClick={() => undefined}>
              {t("design.processes.importDraft")}
            </Button>
          </span>
        }
      />
      <FilterBar
        onQuery={() => {
          setQuery({ keyword: draftKeyword, status: draftStatus, page: 1 });
        }}
        onReset={() => {
          setDraftKeyword("");
          setDraftStatus("");
          setQuery({ keyword: "", status: "", page: 1 });
        }}
      >
        <FilterField label={t("design.processes.filterKeyword")}>
          <Input
            value={draftKeyword}
            onChange={setDraftKeyword}
            ariaLabel={t("design.processes.filterKeyword")}
            placeholder="defKey / 名称"
          />
        </FilterField>
        <FilterField label={t("design.processes.filterStatus")}>
          <Select
            value={draftStatus}
            onChange={setDraftStatus}
            ariaLabel={t("design.processes.filterStatus")}
            options={[
              { value: "", label: t("design.processes.filterAll") },
              { value: "EDITING", label: t("design.processes.statusEditing") },
              { value: "PUBLISHED", label: t("design.processes.statusPublished") },
              { value: "SUSPENDED", label: t("design.processes.statusSuspended") },
            ]}
          />
        </FilterField>
      </FilterBar>
      <Panel flush {...stylex.props(styles.tableCard)}>
        <DataTable<ProcessDefinition>
          columns={[
            {
              key: "defKey",
              label: t("design.processes.colDefKey"),
              mono: true,
              render: (row) => <KeyCap>{row.defKey}</KeyCap>,
            },
            { key: "name", label: t("design.processes.colName") },
            {
              key: "latestVersion",
              label: t("design.processes.colVersion"),
              align: "right",
              render: (row) => (row.latestVersion === 0 ? "—" : `v${row.latestVersion}`),
            },
            {
              key: "status",
              label: t("design.processes.colStatus"),
              render: (row) => <StatusTag status={row.status ?? "EDITING"} />,
            },
            {
              key: "updateTime",
              label: t("design.processes.colUpdated"),
              align: "right",
              render: (row) => fmtDateTime(row.updateTime),
            },
          ]}
          rows={rows}
          rowKey={(row) => row.defKey}
          loading={defsQuery.isPending}
          empty={filtering ? t("design.processes.filterEmpty") : t("design.processes.empty")}
          rowActions={(row) => (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => {
                void navigate({ href: `/design/processes/${row.defKey}` });
              }}
            >
              {t("design.processes.actionDesign")}
            </Button>
          )}
          ariaLabel="流程定义清单"
        />
        {total > 0 && (
          <div {...stylex.props(styles.paginationRow)}>
            <Pagination
              page={page}
              pageSize={pageSize}
              total={total}
              onChange={(nextPage, nextPageSize) => {
                setQuery({ page: nextPage, size: nextPageSize });
              }}
              ariaLabel="流程定义清单分页"
            />
          </div>
        )}
      </Panel>
    </div>
  );
}
