import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { usePlanMutations, useTable } from "./api";

// 建模画布页（/design/tables/$tableKey——路由化拆分：清单页是切换入口，本页不再保留左栏表清单）。
// L1 纵向堆叠块：列定义 / 索引定义 / 表组拓扑；操作行 = 生成方案（成功跳方案与审核页）。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  crumbbar: {
    alignItems: "center",
    display: "flex",
    gap: 10,
    padding: "8px 24px 0",
  },
  crumbLink: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    padding: 0,
    textDecoration: "underline",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbMono: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    maxWidth: 1560,
    marginInline: "auto",
    width: "100%",
    gap: 12,
    padding: "16px 24px 8px",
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
  blockTitle: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    display: "flex",
    fontSize: 14,
    fontWeight: 600,
    gap: 7,
    marginBottom: 10,
    paddingBottom: 8,
  },
  cols: {
    borderCollapse: "collapse",
    fontSize: 12.5,
    width: "100%",
  },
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
    fontFamily: "var(--kx-font-mono)",
    fontVariantNumeric: "tabular-nums",
    padding: "6px 8px",
    verticalAlign: "top",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
  },
  btn: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border-2)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    gap: 5,
    minHeight: 28,
    padding: "3px 10px",
  },
  btnPrimary: {
    backgroundColor: "var(--kx-primary)",
    borderColor: "var(--kx-primary)",
    color: "var(--kx-primary-fg)",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
});

export function TableModelingPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { tableKey } = useParams({ from: "/design/tables/$tableKey" });
  const { data: def, isPending, isError } = useTable(tableKey);
  const { generate } = usePlanMutations();
  const [msg, setMsg] = useState<string | null>(null);

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <button
          type="button"
          {...stylex.props(styles.crumbLink)}
          onClick={() => void navigate({ to: "/design/tables" })}
        >
          {t("tables.backToList")}
        </button>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbMono)}>{tableKey}</span>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("tables.tabModeling")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>
            列定义 · {tableKey}（v{def?.currentStructureVersion ?? 0}）
          </div>
          {isPending ? (
            <span {...stylex.props(styles.muted)}>加载中…</span>
          ) : isError || def === null ? (
            <span {...stylex.props(styles.muted)}>{t("tables.modelNotFound")}</span>
          ) : (
            <table {...stylex.props(styles.cols)}>
              <thead>
                <tr>
                  <th {...stylex.props(styles.colsTh)}>列名</th>
                  <th {...stylex.props(styles.colsTh)}>类型</th>
                  <th {...stylex.props(styles.colsTh)}>可空</th>
                  <th {...stylex.props(styles.colsTh)}>注释</th>
                </tr>
              </thead>
              <tbody>
                {def.columns.map((col) => (
                  <tr key={col.columnName}>
                    <td {...stylex.props(styles.colsTd)}>{col.columnName}</td>
                    <td>
                      {col.columnType}
                      {col.length !== undefined && col.length !== null ? `(${col.length})` : ""}
                      {col.columnType === "decimal"
                        ? `(${col.precision ?? ""},${col.scale ?? ""})`
                        : ""}
                    </td>
                    <td>{col.nullable ? "是" : "否"}</td>
                    <td {...stylex.props(styles.muted)}>{col.comment ?? "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <div {...stylex.props(styles.note)}>{t("tables.hintWhitelist")}</div>
        </div>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>索引定义</div>
          {(def?.indexes ?? []).length === 0 ? (
            <span {...stylex.props(styles.muted)}>—</span>
          ) : (
            (def?.indexes ?? []).map((idx) => (
              <div key={idx.indexName} {...stylex.props(styles.muted)}>
                {idx.indexName} · {idx.unique ? "UNIQUE" : "BTREE"} · {idx.columns.join(", ")}
              </div>
            ))
          )}
        </div>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>表组拓扑</div>
          <div {...stylex.props(styles.muted)}>ORDER 根 = kx_work_order（平台资产，不可绑定）</div>
          <div {...stylex.props(styles.muted)}>本表角色 = {def?.role ?? "—"}</div>
          <div {...stylex.props(styles.note)}>
            类型相容矩阵（compatMatrix）唯一出处 =
            modeling.table——绑定编辑器与发布校验同源消费（绑定面随表单子域批次启用）。
          </div>
        </div>
        <div {...stylex.props(styles.toolrow)}>
          <button
            type="button"
            {...stylex.props(styles.btn, styles.btnPrimary)}
            disabled={generate.isPending}
            onClick={() => {
              void generate
                .mutateAsync(tableKey)
                .then(() => {
                  void navigate({
                    to: "/design/tables/$tableKey/plans",
                    params: { tableKey },
                  });
                })
                .catch((e: unknown) => {
                  setMsg(e instanceof Error ? e.message : String(e));
                });
            }}
          >
            {t("tables.btnGenerate")}
          </button>
          {msg !== null && <span {...stylex.props(styles.note)}>{msg}</span>}
        </div>
      </div>
    </div>
  );
}
