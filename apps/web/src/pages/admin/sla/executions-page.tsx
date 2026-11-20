import { Button, Empty, Pagination, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, isNotImplemented, useEscalationExecutionsPage } from "./api";

// 档位执行记录查询页（/admin/sla/executions——契约先行，后端实现随 S4 升级链执行批）。
// 消费形态 = 按契约查询（businessKey/escalationKey 至少其一 + page/size 服务端分页）；
// 后端 50101 → Empty 降级态「实现随 S4」不判错死循环（retry: false 口径在 api 层 query 上
// 以 isNotImplemented 呈现降级，查询不自动重试 501）。

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", flex: 1, minWidth: 0 },
  crumbbar: { alignItems: "center", display: "flex", gap: 10, padding: "8px 24px 0" },
  crumb: { color: "var(--kx-fg-muted)", fontSize: 12 },
  crumbCurrent: { color: "var(--kx-fg)", fontWeight: 500 },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "12px 24px 16px",
  },
  inner: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
  filterbar: {
    alignItems: "flex-end",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  filterInput: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12.5,
    height: 28,
    paddingInline: 8,
    width: 240,
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  cols: { borderCollapse: "collapse", fontSize: 12.5, width: "100%" },
  colsTh: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    padding: "6px 8px",
    textAlign: "left",
  },
  colsTd: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    padding: "6px 8px",
    verticalAlign: "top",
  },
  mono: { fontFamily: "var(--kx-font-mono)" },
  muted: { color: "var(--kx-fg-muted)" },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
});

export function EscalationExecutionsPage() {
  const { t } = useTranslation();
  const [businessKeyInput, setBusinessKeyInput] = useState("");
  const [escalationKeyInput, setEscalationKeyInput] = useState("");
  // applied 分离（C8 数据查询页先例——回车/按钮点击才发请求）
  const [applied, setApplied] = useState<{ businessKey: string; escalationKey: string } | null>(
    null,
  );
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [guardHint, setGuardHint] = useState("");

  const enabled =
    applied !== null && (applied.businessKey.trim() !== "" || applied.escalationKey.trim() !== "");
  const query = useEscalationExecutionsPage({
    businessKey: applied?.businessKey ?? "",
    escalationKey: applied?.escalationKey ?? "",
    page,
    pageSize,
    enabled,
  });

  const rows = query.data?.items ?? [];
  const total = query.data?.total ?? 0;
  const notImplemented = query.isError && isNotImplemented(query.error);

  function applyQuery(): void {
    setGuardHint("");
    const businessKey = businessKeyInput.trim();
    const escalationKey = escalationKeyInput.trim();
    if (businessKey === "" && escalationKey === "") {
      setGuardHint(t("sla.executions.filterRequired"));
      return;
    }
    setPage(1);
    setApplied({ businessKey, escalationKey });
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.sla")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("sla.executions.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.filterbar)}>
            <div {...stylex.props(styles.fieldCol)}>
              <span {...stylex.props(styles.fieldLabel)}>
                {t("sla.executions.filterBusinessKey")}
              </span>
              <input
                {...stylex.props(styles.filterInput)}
                value={businessKeyInput}
                onChange={(e) => setBusinessKeyInput(e.target.value)}
                aria-label={t("sla.executions.filterBusinessKey")}
                onKeyDown={(e) => {
                  if (e.key === "Enter") applyQuery();
                }}
              />
            </div>
            <div {...stylex.props(styles.fieldCol)}>
              <span {...stylex.props(styles.fieldLabel)}>
                {t("sla.executions.filterEscalationKey")}
              </span>
              <input
                {...stylex.props(styles.filterInput)}
                value={escalationKeyInput}
                onChange={(e) => setEscalationKeyInput(e.target.value)}
                aria-label={t("sla.executions.filterEscalationKey")}
                onKeyDown={(e) => {
                  if (e.key === "Enter") applyQuery();
                }}
              />
            </div>
            <Button size="sm" variant="primary" onClick={applyQuery}>
              {t("sla.common.query")}
            </Button>
            <span {...stylex.props(styles.muted, styles.fieldLabel)}>
              {t("sla.executions.filterHint")}
            </span>
          </div>
          <div {...stylex.props(styles.block)}>
            {notImplemented ? (
              <Empty text={t("sla.executions.notImplemented")} />
            ) : query.isError ? (
              <div {...stylex.props(styles.error)} role="alert">
                {t("sla.executions.queryFailed", { message: errText(query.error) })}
              </div>
            ) : applied === null || !enabled ? (
              <Empty text={t("sla.executions.initialEmpty")} />
            ) : query.isPending ? (
              <span {...stylex.props(styles.muted)}>{t("sla.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("sla.executions.emptyResult")} />
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colId")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colEscalation")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colObject")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colTier")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colTrigger")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colAction")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colTargets")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colStatus")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colDetail")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.executions.colExecutedAt")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((row) => (
                    <tr key={row.id}>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{row.id}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{row.escalationKey}</td>
                      <td {...stylex.props(styles.colsTd)}>
                        {row.objectType} {row.businessKey ?? row.objectKey}
                      </td>
                      <td {...stylex.props(styles.colsTd)}>{row.tierIndex}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{row.triggerType}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{row.action}</td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>
                        {(row.targets ?? []).join("、") || "—"}
                      </td>
                      <td>
                        <Tag
                          tone={
                            row.status === "SUCCESS"
                              ? "success"
                              : row.status === "FAILED"
                                ? "danger"
                                : "muted"
                          }
                        >
                          {t(`sla.executions.status${row.status}`)}
                        </Tag>
                      </td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>{row.detail ?? "—"}</td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>{row.executedAt}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
          {guardHint !== "" && (
            <div {...stylex.props(styles.error)} role="alert">
              {guardHint}
            </div>
          )}
          {enabled && !query.isError && total > 0 && (
            <Pagination
              page={page}
              pageSize={pageSize}
              total={total}
              onChange={(nextPage, nextPageSize) => {
                setPage(nextPage);
                setPageSize(nextPageSize);
              }}
              ariaLabel={t("sla.executions.title")}
            />
          )}
        </div>
      </div>
    </div>
  );
}
