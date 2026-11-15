// 流程表单清单页（R15 §11.1 P1——流程表单新主入口；旧 /design/forms 保留表单资产维度，两者不合并）。
// GET /flow-forms 501 占位期：页面框架照常落码，查询失败降级横幅「随 R15-4 批解锁」。
// 新建 = 复用表单资产创建（POST /forms 既有端点）后深链七步工作台（选表起手在步②）。
import { ApiError, createKortexClient } from "@kortex/api-client";
import { Button, Dialog, Empty, Input, Panel, Select, Tag, toast } from "@kortex/ui";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { isNotImplementedError, useFlowForms } from "./api";

// "/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0, padding: 16 },
  banner: {
    backgroundColor: "var(--kx-warning-soft, var(--kx-surface-2))",
    borderColor: "var(--kx-warning)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  errorBanner: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-danger)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  filterRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  filterLabel: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  filterSelect: { width: 160 },
  filterInput: { width: 200 },
  spacer: { flex: 1 },
  table: { width: "100%", borderCollapse: "collapse", fontSize: 12.5 },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontWeight: 400,
    padding: "6px 10px",
    textAlign: "left",
  },
  td: { borderBottom: "1px solid var(--kx-border)", color: "var(--kx-fg)", padding: "6px 10px" },
  rowHover: { ":hover": { backgroundColor: "var(--kx-surface-2)" } },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  link: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    padding: 0,
    textDecoration: "underline",
  },
  pager: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    fontSize: 12,
    gap: 8,
  },
  formRow: { display: "flex", flexDirection: "column", gap: 4 },
  fieldError: { color: "var(--kx-danger)", fontSize: 12 },
});

type FlowFormSummary = import("@kortex/api-client").components["schemas"]["FlowFormSummary"];

function statusTone(status: string): "success" | "warning" | "muted" {
  if (status === "PUBLISHED") return "success";
  if (status === "READY") return "warning";
  return "muted";
}

export function FlowFormsListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [page, setPage] = useState(1);
  const [status, setStatus] = useState("");
  const [woType, setWoType] = useState("");
  const [createOpen, setCreateOpen] = useState(false);
  const [formKey, setFormKey] = useState("");
  const [name, setName] = useState("");
  const [createError, setCreateError] = useState<string | null>(null);

  const flowForms = useFlowForms({
    page,
    status: status || undefined,
    woType: woType || undefined,
  });
  const items: FlowFormSummary[] = flowForms.data?.items ?? [];
  const degraded = flowForms.error !== null && isNotImplementedError(flowForms.error);
  const failed = flowForms.error !== null && !degraded;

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
      <Panel title={t("flowForms.title")} hint={t("flowForms.listHint")}>
        <div {...stylex.props(styles.filterRow)}>
          <span {...stylex.props(styles.filterLabel)}>{t("flowForms.filterStatus")}</span>
          <div {...stylex.props(styles.filterSelect)}>
            <Select
              value={status}
              onChange={setStatus}
              ariaLabel={t("flowForms.filterStatus")}
              options={[
                { value: "", label: t("flowForms.filterAll") },
                { value: "DRAFT", label: t("flowForms.statusDraft") },
                { value: "READY", label: t("flowForms.statusReady") },
                { value: "PUBLISHED", label: t("flowForms.statusPublished") },
              ]}
            />
          </div>
          <span {...stylex.props(styles.filterLabel)}>{t("flowForms.filterWoType")}</span>
          <div {...stylex.props(styles.filterInput)}>
            <Input
              value={woType}
              onChange={setWoType}
              ariaLabel={t("flowForms.filterWoType")}
              placeholder="010204"
            />
          </div>
          <div {...stylex.props(styles.spacer)} />
          <Button variant="secondary" size="sm" onClick={() => setCreateOpen(true)}>
            {t("flowForms.btnCreate")}
          </Button>
          <Button
            variant="secondary"
            size="sm"
            onClick={() => void navigate({ to: "/design/tables" })}
          >
            {t("flowForms.btnCreateTable")}
          </Button>
        </div>
        <table {...stylex.props(styles.table)}>
          <thead>
            <tr>
              <th {...stylex.props(styles.th)}>{t("flowForms.colName")}</th>
              <th {...stylex.props(styles.th)}>{t("flowForms.colFormKey")}</th>
              <th {...stylex.props(styles.th)}>{t("flowForms.colWoType")}</th>
              <th {...stylex.props(styles.th)}>{t("flowForms.colStatus")}</th>
              <th {...stylex.props(styles.th)}>{t("flowForms.colRelease")}</th>
              <th {...stylex.props(styles.th)}>{t("flowForms.colUpdated")}</th>
              <th {...stylex.props(styles.th)}>{t("flowForms.colOp")}</th>
            </tr>
          </thead>
          <tbody>
            {items.map((item) => (
              <tr key={item.formKey} {...stylex.props(styles.rowHover)}>
                <td {...stylex.props(styles.td)}>{item.name}</td>
                <td {...stylex.props(styles.td, styles.mono)}>{item.formKey}</td>
                <td {...stylex.props(styles.td, styles.mono)}>{item.woTypeCode ?? "—"}</td>
                <td {...stylex.props(styles.td)}>
                  <Tag tone={statusTone(item.status)} dot>
                    {item.status}
                  </Tag>
                </td>
                <td {...stylex.props(styles.td, styles.mono)}>
                  {item.latestReleaseVersion === null || item.latestReleaseVersion === undefined
                    ? t("flowForms.noRelease")
                    : `v${item.latestReleaseVersion}`}
                </td>
                <td {...stylex.props(styles.td, styles.mono)}>
                  {item.updatedAt.slice(0, 16).replace("T", " ")}
                </td>
                <td {...stylex.props(styles.td)}>
                  <button
                    type="button"
                    {...stylex.props(styles.link)}
                    onClick={() => {
                      void navigate({
                        to: "/design/flow-forms/$formKey",
                        params: { formKey: item.formKey },
                      });
                    }}
                  >
                    {t("flowForms.actionOpen")}
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {items.length === 0 && !degraded && !failed && <Empty text={t("flowForms.empty")} />}
        <div {...stylex.props(styles.pager)}>
          <span>
            {t("flowForms.totalRows", { total: flowForms.data?.total ?? 0 })} ·{" "}
            {t("flowForms.pageOf", {
              page: flowForms.data?.page ?? page,
              totalPages: flowForms.data?.totalPages ?? 1,
            })}
          </span>
          <Button
            size="sm"
            disabled={page <= 1}
            onClick={() => {
              setPage((p) => Math.max(1, p - 1));
            }}
          >
            {t("flowForms.prevPage")}
          </Button>
          <Button
            size="sm"
            disabled={(flowForms.data?.totalPages ?? 1) <= page}
            onClick={() => {
              setPage((p) => p + 1);
            }}
          >
            {t("flowForms.nextPage")}
          </Button>
        </div>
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
          <span {...stylex.props(styles.filterLabel)}>{t("flowForms.createFormKey")}</span>
          <Input
            value={formKey}
            onChange={setFormKey}
            mono
            ariaLabel={t("flowForms.createFormKey")}
          />
          <span {...stylex.props(styles.filterLabel)}>{t("flowForms.createFormKeyHint")}</span>
          <span {...stylex.props(styles.filterLabel)}>{t("flowForms.createName")}</span>
          <Input value={name} onChange={setName} ariaLabel={t("flowForms.createName")} />
          {createError !== null && <span {...stylex.props(styles.fieldError)}>{createError}</span>}
          <div {...stylex.props(styles.filterRow)}>
            <div {...stylex.props(styles.spacer)} />
            <Button variant="primary" disabled={!canSubmit} onClick={() => create.mutate()}>
              {t("adminMeta.common.create")}
            </Button>
          </div>
        </div>
      </Dialog>
    </div>
  );
}
