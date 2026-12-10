// 表单清单页（P1 列表原型——模板 A +：页头/筛选卡/表格卡/分页统一骨架；
// FD2 单宿主深链入口）。筛选与分页进 URL（listSearch 槽位：status 服务端下推；keyword 契约
// 无此过滤参数——当页客户端过滤）；E2E 命名空间默认隐藏（?showE2E=1 放行）。
// 新建 = 独立页 /design/forms/new（弹框升页，路由接线随 C1——navigate href 形态）。
import { createKortexClient } from "@kortex/api-client";
import {
  Button,
  DataTable,
  Dialog,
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
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { isE2eName, fmtDateTime } from "../../../lib/fmt";
import { ensureDesignStrings } from "../strings";
import { useFormStatusAction } from "./status-actions";

// "/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）
const client = createKortexClient("/api");

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  tableCard: { borderRadius: 10, padding: 0 },
  paginationRow: { marginTop: 10, paddingInline: 14, paddingBottom: 12 },
  moreActions: { display: "flex", flexDirection: "column", gap: 8 },
});

type FormDef = import("@kortex/api-client").components["schemas"]["FormDef"];
type FormDefPage = import("@kortex/api-client").components["schemas"]["FormDefPage"];

/** 状态词表 → Tag tone（DRAFT draft / PUBLISHED primary / 停用 muted
 * 契约词表为 DRAFT/PUBLISHED/DISABLED，无 ARCHIVED 位） */
function StatusTag({ status, version }: { status: string; version: number }) {
  const { t } = useTranslation();
  if (status === "PUBLISHED") {
    return (
      <Tag tone="primary" dot>
        {t("forms.statusPublished")} v{version}
      </Tag>
    );
  }
  if (status === "DISABLED") {
    return <Tag tone="muted">{t("forms.statusDisabled")}</Tag>;
  }
  return <Tag tone="draft">{t("forms.statusDraft")}</Tag>;
}

export function FormsListPage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  // URL 状态：listSearch 槽位读——keyword/status/page/size
  const search = useSearch({ from: "/design/forms" });
  const keyword = search.keyword ?? "";
  const status = search.status ?? "";
  const page = search.page ?? 1;
  const pageSize = search.size ?? 20;
  const showE2E =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("showE2E") === "1";

  // 筛选草稿（FilterBar 查询/重置承载——值进 URL 由查询动作统一写）
  const [draftKeyword, setDraftKeyword] = useState(keyword);
  const [draftStatus, setDraftStatus] = useState(status);
  const [moreOpenKey, setMoreOpenKey] = useState<string | null>(null);
  const statusAction = useFormStatusAction();

  const setQuery = (patch: {
    keyword?: string;
    status?: string;
    page?: number;
    size?: number;
  }): void => {
    const merged = { keyword, status, page, size: pageSize, ...patch };
    const next: Record<string, string | number> = {};
    if (merged.keyword !== "") next.keyword = merged.keyword;
    if (merged.status !== "") next.status = merged.status;
    if (merged.page !== 1) next.page = merged.page;
    if (merged.size !== 20) next.size = merged.size;
    void navigate({ to: "/design/forms", search: next });
  };

  const forms = useQuery({
    queryKey: ["forms", "page", page, pageSize, status],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<FormDefPage> => {
      const { data } = await client.GET("/forms", {
        params: { query: { page, size: pageSize, status: status || undefined } },
      });
      // /forms Page 载体为瘦身形（items + total）——page/size 以本地分页态为权威
      return data ?? { items: [], total: 0 };
    },
  });

  const filtered = (forms.data?.items ?? []).filter((form) => {
    if (!showE2E && isE2eName(form.formKey, form.name)) return false;
    if (keyword !== "") {
      const text = keyword.trim().toLowerCase();
      const hit =
        form.formKey.toLowerCase().includes(text) || form.name.toLowerCase().includes(text);
      if (!hit) return false;
    }
    return true;
  });
  const moreForm = (forms.data?.items ?? []).find((form) => form.formKey === moreOpenKey) ?? null;
  const total = forms.data?.total ?? 0;
  const filtering = keyword !== "" || status !== "";

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("forms.title")}
        desc={t("design.forms.descOf", { total })}
        actions={
          <Button
            variant="primary"
            size="sm"
            onClick={() => {
              void navigate({ href: "/design/forms/new" });
            }}
          >
            {t("forms.btnCreate")}
          </Button>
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
        <FilterField label={t("design.forms.filterKeyword")}>
          <Input
            value={draftKeyword}
            onChange={setDraftKeyword}
            ariaLabel={t("design.forms.filterKeyword")}
            placeholder="formKey / 名称"
          />
        </FilterField>
        <FilterField label={t("design.forms.filterStatus")}>
          <Select
            value={draftStatus}
            onChange={setDraftStatus}
            ariaLabel={t("design.forms.filterStatus")}
            options={[
              { value: "", label: t("design.forms.filterAll") },
              { value: "DRAFT", label: t("forms.statusDraft") },
              { value: "PUBLISHED", label: t("forms.statusPublished") },
              { value: "DISABLED", label: t("forms.statusDisabled") },
            ]}
          />
        </FilterField>
      </FilterBar>
      <Panel flush {...stylex.props(styles.tableCard)}>
        <DataTable<FormDef>
          columns={[
            {
              key: "formKey",
              label: t("forms.colFormKey"),
              mono: true,
              render: (form) => <KeyCap>{form.formKey}</KeyCap>,
            },
            { key: "name", label: t("forms.colName") },
            {
              key: "status",
              label: t("forms.colStatus"),
              render: (form) => <StatusTag status={form.status} version={form.currentVersion} />,
            },
            {
              key: "currentVersion",
              label: t("forms.colVersion"),
              align: "right",
              render: (form) => form.currentVersion,
            },
            {
              key: "woTypeCode",
              label: t("forms.colWoType"),
              render: (form) =>
                form.woTypeCode !== null && form.woTypeCode !== undefined ? (
                  <KeyCap tone="violet">{form.woTypeCode}</KeyCap>
                ) : (
                  "—"
                ),
            },
            {
              key: "updateTime",
              label: t("forms.colUpdated"),
              align: "right",
              render: (form) => fmtDateTime(form.updateTime),
            },
          ]}
          rows={filtered}
          rowKey={(form) => form.formKey}
          loading={forms.isPending}
          empty={filtering ? t("design.forms.filterEmpty") : t("forms.emptyHint")}
          emptyAction={
            filtering ? undefined : (
              <Button
                variant="primary"
                size="sm"
                onClick={() => {
                  void navigate({ href: "/design/forms/new" });
                }}
              >
                {t("forms.btnCreate")}
              </Button>
            )
          }
          rowActions={(form) => (
            <>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  void navigate({
                    to: "/design/forms/$formKey",
                    params: { formKey: form.formKey },
                  });
                }}
              >
                {t("forms.actionDesign")}
              </Button>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  void navigate({
                    to: "/design/forms/$formKey/preview",
                    params: { formKey: form.formKey },
                  });
                }}
              >
                {t("design.forms.actionPreview")}
              </Button>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  setMoreOpenKey(form.formKey);
                }}
              >
                {t("design.forms.more")}
              </Button>
            </>
          )}
          ariaLabel="表单清单"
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
              ariaLabel="表单清单分页"
            />
          </div>
        )}
      </Panel>
      <Dialog
        open={moreOpenKey !== null}
        onOpenChange={(open) => {
          if (!open) setMoreOpenKey(null);
        }}
        title={t("design.forms.moreTitle")}
        hint={moreOpenKey ?? undefined}
        width={360}
        footer={
          <Button size="sm" onClick={() => setMoreOpenKey(null)}>
            关闭
          </Button>
        }
      >
        <div {...stylex.props(styles.moreActions)}>
          <Button
            variant="secondary"
            size="sm"
            onClick={() => {
              if (moreOpenKey !== null) {
                void navigate({ href: `/design/forms/${moreOpenKey}/versions` });
              }
              setMoreOpenKey(null);
            }}
          >
            {t("design.forms.actionVersions")}
          </Button>
          {moreForm !== null &&
            (moreForm.status === "PUBLISHED" || moreForm.status === "DISABLED") && (
              <Button
                variant={moreForm.status === "DISABLED" ? "primary" : "danger"}
                size="sm"
                onClick={() => {
                  statusAction.mutate({
                    formKey: moreForm.formKey,
                    action: moreForm.status === "DISABLED" ? "enable" : "disable",
                  });
                  setMoreOpenKey(null);
                }}
              >
                {moreForm.status === "DISABLED"
                  ? t("forms.actionEnable")
                  : t("forms.actionDisable")}
              </Button>
            )}
        </div>
      </Dialog>
    </div>
  );
}
