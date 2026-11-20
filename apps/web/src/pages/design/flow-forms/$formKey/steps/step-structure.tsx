// 步① 表结构（R15 §11.3①——表资产清单/新建入口 + 就绪卡 + 列预览；本步不建表列，
// 建表/审核深链数据表建模器 ?from=flowform 回跳语义挂账 tables 批）。
import { Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useTable, useTables } from "../../../tables/api";
import { readinessMap } from "../../session";
import type { FlowFormDetail } from "../../api";

const styles = stylex.create({
  layout: { alignItems: "start", display: "flex", gap: 12, minWidth: 0 },
  left: { flex: "1 1 0%", minWidth: 0 },
  right: { flex: "0 0 320px", minWidth: 0 },
  banner: {
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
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
  rowActive: { cursor: "pointer" },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  draftHint: { color: "var(--kx-warning)", fontSize: 12 },
});

export function StepStructure({
  detail,
  onGoTables,
}: {
  detail: FlowFormDetail;
  onGoTables: () => void;
}) {
  const { t } = useTranslation();
  const tables = useTables();
  const [selected, setSelected] = useState<string | null>(null);
  const tableDetail = useTable(selected);
  const readiness = readinessMap(detail.readiness);
  const step1 = readiness["1"];
  const rows = tables.data ?? [];
  const columns = tableDetail.data?.columns ?? [];

  return (
    <div>
      {!step1.ready && (
        <div {...stylex.props(styles.banner)}>
          {t("flowForms.stepNotReady", { reason: step1.reason })}
        </div>
      )}
      <div {...stylex.props(styles.layout)}>
        <div {...stylex.props(styles.left)}>
          {rows.length === 0 ? (
            <div {...stylex.props(styles.muted)}>{t("flowForms.s1NoTables")} </div>
          ) : (
            <table {...stylex.props(styles.table)}>
              <thead>
                <tr>
                  <th {...stylex.props(styles.th)}>{t("flowForms.s1ColName")}</th>
                  <th {...stylex.props(styles.th)}>{t("flowForms.s1ColDisplay")}</th>
                  <th {...stylex.props(styles.th)}>{t("flowForms.s1ColVersion")}</th>
                  <th {...stylex.props(styles.th)}>{t("flowForms.s1ColStatus")}</th>
                  <th {...stylex.props(styles.th)}>{t("flowForms.s1ColDrift")}</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((entry) => {
                  const draft = entry.status !== "ACTIVE";
                  return (
                    <tr
                      key={entry.tableName}
                      title={draft ? t("flowForms.s1DraftHint") : undefined}
                      {...stylex.props(styles.rowHover, !draft && styles.rowActive)}
                      onClick={() => {
                        if (!draft) setSelected(entry.tableName);
                      }}
                    >
                      <td {...stylex.props(styles.td, styles.mono)}>
                        {entry.tableName}
                        {draft && (
                          <span {...stylex.props(styles.draftHint)}>
                            {" "}
                            · {t("flowForms.s1DraftHint")}
                          </span>
                        )}
                      </td>
                      <td {...stylex.props(styles.td)}>{entry.displayName ?? "—"}</td>
                      <td {...stylex.props(styles.td, styles.mono)}>
                        v{entry.currentStructureVersion}
                      </td>
                      <td {...stylex.props(styles.td)}>
                        <Tag tone={draft ? "muted" : "success"}>{entry.status}</Tag>
                      </td>
                      <td {...stylex.props(styles.td, styles.mono)}>{entry.driftStatus}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          )}
          <div style={{ marginTop: 12 }}>
            <button type="button" onClick={onGoTables} style={linkStyle}>
              {t("flowForms.s1GoTables")} →
            </button>
          </div>
        </div>
        <div {...stylex.props(styles.right)}>
          {selected === null ? (
            <div {...stylex.props(styles.muted)}>{t("flowForms.s1NoTableSelected")}</div>
          ) : (
            <div>
              <div {...stylex.props(styles.mono)}>{selected}</div>
              <table {...stylex.props(styles.table)} style={{ marginTop: 8 }}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colFieldKey")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colDataType")}</th>
                  </tr>
                </thead>
                <tbody>
                  {columns.map((column) => (
                    <tr key={column.columnName}>
                      <td {...stylex.props(styles.td, styles.mono)}>{column.columnName}</td>
                      <td {...stylex.props(styles.td, styles.mono)}>{column.columnType}</td>
                    </tr>
                  ))}
                  {columns.length === 0 && (
                    <tr>
                      <td {...stylex.props(styles.td, styles.muted)} colSpan={2}>
                        {t("flowForms.s1NoColumns")}
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

const linkStyle = {
  backgroundColor: "transparent",
  borderStyle: "none",
  color: "var(--kx-primary)",
  cursor: "pointer",
  fontFamily: "var(--kx-font-sans)",
  fontSize: 12.5,
  padding: 0,
  textDecoration: "underline",
} as const;
