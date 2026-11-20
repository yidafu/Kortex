// 表单清单页（P1 列表原型——承 process-forms 更名 + 裁流程反查投影列 R1；FD2 单宿主深链入口）。
// 分页：GET /forms 契约带 page/size → 服务端分页（Page 载体 total 随响应带出）。
import { createKortexClient } from "@kortex/api-client";
import { Button, Dialog, Empty, Input, KeyCap, Pagination, Panel, Tag } from "@kortex/ui";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";

// "/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0, padding: "16px 24px" },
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
  fieldRow: { display: "flex", flexDirection: "column", gap: 12 },
});

type FormDef = import("@kortex/api-client").components["schemas"]["FormDef"];
type FormDefPage = import("@kortex/api-client").components["schemas"]["FormDefPage"];

export function FormsListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [createOpen, setCreateOpen] = useState(false);
  const [name, setName] = useState("");
  const [formKey, setFormKey] = useState("");
  // 服务端分页态（翻页 = setState → queryKey 变化 → 真实 refetch）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const forms = useQuery({
    queryKey: ["forms", "page", page, pageSize],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<FormDefPage> => {
      const { data } = await client.GET("/forms", { params: { query: { page, size: pageSize } } });
      // /forms Page 载体为瘦身形（items + total）——page/size 以本地分页态为权威
      return data ?? { items: [], total: 0 };
    },
  });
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
      setCreateOpen(false);
      setName("");
      setFormKey("");
    },
  });
  const items = forms.data?.items ?? [];
  const total = forms.data?.total ?? 0;
  return (
    <div {...stylex.props(styles.page)}>
      <Panel
        title={t("forms.title")}
        actions={
          <Button variant="primary" size="sm" onClick={() => setCreateOpen(true)}>
            {t("forms.btnCreate")}
          </Button>
        }
        flush
      >
        {items.length === 0 ? (
          <Empty
            text={t("forms.emptyHint")}
            action={
              <Button variant="primary" size="sm" onClick={() => setCreateOpen(true)}>
                {t("forms.btnCreate")}
              </Button>
            }
          />
        ) : (
          <table {...stylex.props(styles.table)}>
            <thead>
              <tr>
                <th {...stylex.props(styles.th)}>{t("forms.colFormKey")}</th>
                <th {...stylex.props(styles.th)}>{t("forms.colName")}</th>
                <th {...stylex.props(styles.th)}>{t("forms.colStatus")}</th>
                <th {...stylex.props(styles.th)}>{t("forms.colVersion")}</th>
                <th {...stylex.props(styles.th)}>{t("forms.colWoType")}</th>
                <th {...stylex.props(styles.th)}>{t("forms.colUpdated")}</th>
                <th {...stylex.props(styles.th)}> </th>
              </tr>
            </thead>
            <tbody>
              {items.map((form: FormDef) => (
                <tr key={form.formKey} {...stylex.props(styles.rowHover)}>
                  <td {...stylex.props(styles.td)}>
                    <KeyCap>{form.formKey}</KeyCap>
                  </td>
                  <td {...stylex.props(styles.td)}>{form.name}</td>
                  <td {...stylex.props(styles.td)}>
                    <StatusTag status={form.status} version={form.currentVersion} />
                  </td>
                  <td {...stylex.props(styles.td)}>{form.currentVersion}</td>
                  <td {...stylex.props(styles.td)}>
                    {form.woTypeCode !== null ? (
                      <KeyCap tone="violet">{form.woTypeCode}</KeyCap>
                    ) : (
                      "—"
                    )}
                  </td>
                  <td {...stylex.props(styles.td)}>{form.updateTime ?? "—"}</td>
                  <td {...stylex.props(styles.td)}>
                    <button
                      type="button"
                      onClick={() => {
                        void navigate({
                          to: "/design/forms/$formKey",
                          params: { formKey: form.formKey },
                        });
                      }}
                      {...stylex.props(styles.link)}
                    >
                      {t("forms.actionDesign")}
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {total > 0 && (
          <Pagination
            page={page}
            pageSize={pageSize}
            total={total}
            onChange={(nextPage, nextPageSize) => {
              setPage(nextPage);
              setPageSize(nextPageSize);
            }}
            ariaLabel="表单清单分页"
          />
        )}
      </Panel>
      <Dialog
        open={createOpen}
        onOpenChange={setCreateOpen}
        title={t("forms.btnCreate")}
        width={420}
        footer={
          <>
            <Button size="sm" onClick={() => setCreateOpen(false)}>
              取消
            </Button>
            <Button
              variant="primary"
              size="sm"
              disabled={name.trim() === "" || formKey.trim() === ""}
              onClick={() => {
                create.mutate();
              }}
            >
              {t("forms.btnCreate")}
            </Button>
          </>
        }
      >
        <div {...stylex.props(styles.fieldRow)}>
          <Input
            value={formKey}
            onChange={setFormKey}
            mono
            placeholder="form_key"
            ariaLabel={t("forms.colFormKey")}
          />
          <Input
            value={name}
            onChange={setName}
            placeholder={t("forms.colName")}
            ariaLabel={t("forms.colName")}
          />
        </div>
      </Dialog>
    </div>
  );
}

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
