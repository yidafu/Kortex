// 流程表单清单页（P1 列表原型——路由布局方案 §5.1 模板 A + §6.2；R15 §11.1：流程表单新主入口）。
// 筛选与分页进 URL（listSearch 槽位：status 服务端下推；woType 契约参数落 keyword URL 槽位——
// validateSearch 无 woType 位）；E2E 命名空间默认隐藏（?showE2E=1 放行）。
// GET /flow-forms 501 占位期：降级横幅呈现。新建 = 复用表单资产创建（POST /forms）后深链七步工作台。
import { ApiError, createKortexClient } from "@kortex/api-client";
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
  ToolbarRow,
  toast,
} from "@kortex/ui";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { fmtDateTime, isE2eName } from "../../../lib/fmt";
import { isNotImplementedError, useFlowForms } from "./api";
import { ensureDesignStrings } from "../strings";

// "/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  tableCard: { borderRadius: 10, padding: 0 },
  paginationRow: { marginTop: 10, paddingInline: 14, paddingBottom: 12 },
  banner: {
    backgroundColor: "var(--kx-warning-soft, var(--kx-surface-2))",
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  errorBanner: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  formRow: { display: "flex", flexDirection: "column", gap: 4 },
  fieldError: { color: "var(--kx-danger)", fontSize: 12 },
});

type FlowFormSummary = import("@kortex/api-client").components["schemas"]["FlowFormSummary"];

/** 状态词表 → 中文 + Tag tone（DRAFT 草稿 muted / READY 就绪 warning / PUBLISHED 已发布 success） */
function StatusTag({ status }: { status: string }) {
  const { t } = useTranslation();
  if (status === "PUBLISHED") {
    return (
      <Tag tone="success" dot>
        {t("design.flow.statusPublished")}
      </Tag>
    );
  }
  if (status === "READY") {
    return (
      <Tag tone="warning" dot>
        {t("design.flow.statusReady")}
      </Tag>
    );
  }
  return (
    <Tag tone="muted" dot>
      {t("design.flow.statusDraft")}
    </Tag>
  );
}

export function FlowFormsListPage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  // URL 状态（§3.4）：listSearch 槽位读——status / keyword（承载 woType 契约参数）/ page / size
  const search = useSearch({ from: "/design/flow-forms" });
  const status = search.status ?? "";
  const woType = search.keyword ?? "";
  const page = search.page ?? 1;
  const pageSize = search.size ?? 20;
  const showE2E =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("showE2E") === "1";

  const [draftStatus, setDraftStatus] = useState(status);
  const [draftWoType, setDraftWoType] = useState(woType);
  const [createOpen, setCreateOpen] = useState(false);
  const [formKey, setFormKey] = useState("");
  const [name, setName] = useState("");
  const [createError, setCreateError] = useState<string | null>(null);

  const setQuery = (patch: {
    keyword?: string;
    status?: string;
    page?: number;
    size?: number;
  }): void => {
    const merged = { keyword: woType, status, page, size: pageSize, ...patch };
    const next: Record<string, string | number> = {};
    if (merged.keyword !== "") next.keyword = merged.keyword;
    if (merged.status !== "") next.status = merged.status;
    if (merged.page !== 1) next.page = merged.page;
    if (merged.size !== 20) next.size = merged.size;
    void navigate({ to: "/design/flow-forms", search: next });
  };

  const flowForms = useFlowForms({
    page,
    pageSize,
    status: status || undefined,
    woType: woType || undefined,
  });
  const rawItems: FlowFormSummary[] = flowForms.data?.items ?? [];
  const items = rawItems.filter((item) => showE2E || !isE2eName(item.formKey, item.name));
  const total = flowForms.data?.total ?? 0;
  const degraded = flowForms.error !== null && isNotImplementedError(flowForms.error);
  const failed = flowForms.error !== null && !degraded;
  const filtering = status !== "" || woType !== "";

  const create = useMutation({
    mutationFn: async () => {
      const { data } = await client.POST("/forms", {
        body: { formKey, name },
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data;
    },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["forms"] });
      void queryClient.invalidateQueries({ queryKey: ["flow-forms"] });
      setCreateOpen(false);
      toast(t("flowForms.created"), "success");
      void navigate({ to: "/design/flow-forms/$formKey", params: { formKey } });
      setFormKey("");
      setName("");
      setCreateError(null);
    },
    onError: (err) => {
      setCreateError(
        t("flowForms.createFailed", {
          message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
        }),
      );
    },
  });

  const canSubmit = formKey.trim() !== "" && name.trim() !== "" && !create.isPending;

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("flowForms.title")}
        desc={t("flowForms.totalRows", { total })}
        actions={
          <>
            <Button
              variant="secondary"
              size="sm"
              onClick={() => {
                void navigate({ to: "/design/tables" });
              }}
            >
              {t("flowForms.btnCreateTable")}
            </Button>
            <Button variant="primary" size="sm" onClick={() => setCreateOpen(true)}>
              {t("flowForms.btnCreate")}
            </Button>
          </>
        }
      />
      {degraded && (
        <div {...stylex.props(styles.banner)}>{t("flowForms.notImplementedBanner")}</div>
      )}
      {failed && (
        <div {...stylex.props(styles.errorBanner)}>
          {t("flowForms.loadFailed", {
            message:
              flowForms.error instanceof ApiError
                ? `${flowForms.error.message}（${flowForms.error.code}）`
                : String(flowForms.error),
          })}
        </div>
      )}
      <FilterBar
        onQuery={() => {
          setQuery({ keyword: draftWoType, status: draftStatus, page: 1 });
        }}
        onReset={() => {
          setDraftWoType("");
          setDraftStatus("");
          setQuery({ keyword: "", status: "", page: 1 });
        }}
      >
        <FilterField label={t("flowForms.filterStatus")}>
          <Select
            value={draftStatus}
            onChange={setDraftStatus}
            ariaLabel={t("flowForms.filterStatus")}
            options={[
              { value: "", label: t("flowForms.filterAll") },
              { value: "DRAFT", label: t("design.flow.statusDraft") },
              { value: "READY", label: t("design.flow.statusReady") },
              { value: "PUBLISHED", label: t("design.flow.statusPublished") },
            ]}
          />
        </FilterField>
        <FilterField label={t("flowForms.filterWoType")}>
          <Input
            value={draftWoType}
            onChange={setDraftWoType}
            ariaLabel={t("flowForms.filterWoType")}
            placeholder="010204"
          />
        </FilterField>
      </FilterBar>
      <Panel flush {...stylex.props(styles.tableCard)}>
        <ToolbarRow left={<span {...stylex.props(styles.hint)}>{t("flowForms.listHint")}</span>} />
        <DataTable<FlowFormSummary>
          columns={[
            { key: "name", label: t("flowForms.colName") },
            {
              key: "formKey",
              label: t("flowForms.colFormKey"),
              mono: true,
              render: (item) => <KeyCap>{item.formKey}</KeyCap>,
            },
            {
              key: "woTypeCode",
              label: t("flowForms.colWoType"),
              render: (item) =>
                item.woTypeCode !== null && item.woTypeCode !== undefined ? (
                  <KeyCap tone="violet">{item.woTypeCode}</KeyCap>
                ) : (
                  "—"
                ),
            },
            {
              key: "status",
              label: t("flowForms.colStatus"),
              render: (item) => <StatusTag status={item.status} />,
            },
            {
              key: "latestReleaseVersion",
              label: t("flowForms.colRelease"),
              render: (item) =>
                item.latestReleaseVersion === null || item.latestReleaseVersion === undefined
                  ? "—"
                  : `v${item.latestReleaseVersion}`,
            },
            {
              key: "updatedAt",
              label: t("flowForms.colUpdated"),
              align: "right",
              render: (item) => fmtDateTime(item.updatedAt),
            },
          ]}
          rows={items}
          rowKey={(item) => item.formKey}
          loading={flowForms.isPending}
          empty={filtering ? t("design.flow.filterEmpty") : t("flowForms.empty")}
          onRowClick={(item) => {
            void navigate({ to: "/design/flow-forms/$formKey", params: { formKey: item.formKey } });
          }}
          rowActions={(item) => (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => {
                void navigate({
                  to: "/design/flow-forms/$formKey",
                  params: { formKey: item.formKey },
                });
              }}
            >
              {t("flowForms.actionOpen")}
            </Button>
          )}
          actionsLabel={t("flowForms.colOp")}
          ariaLabel="流程表单清单"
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
              ariaLabel="流程表单清单分页"
            />
          </div>
        )}
      </Panel>

      <Dialog
        open={createOpen}
        onOpenChange={(open) => {
          setCreateOpen(open);
          if (!open) setCreateError(null);
        }}
        title={t("flowForms.createTitle")}
        hint={t("flowForms.createHint")}
      >
        <div {...stylex.props(styles.formRow)}>
          <span {...stylex.props(styles.hint)}>{t("flowForms.createFormKey")}</span>
          <Input
            value={formKey}
            onChange={setFormKey}
            mono
            ariaLabel={t("flowForms.createFormKey")}
          />
          <span {...stylex.props(styles.hint)}>{t("flowForms.createFormKeyHint")}</span>
          <span {...stylex.props(styles.hint)}>{t("flowForms.createName")}</span>
          <Input value={name} onChange={setName} ariaLabel={t("flowForms.createName")} />
          {createError !== null && <span {...stylex.props(styles.fieldError)}>{createError}</span>}
          <div style={{ display: "flex", gap: 8, justifyContent: "flex-end" }}>
            <Button variant="primary" disabled={!canSubmit} onClick={() => create.mutate()}>
              {t("adminMeta.common.create")}
            </Button>
          </div>
        </div>
      </Dialog>
    </div>
  );
}
