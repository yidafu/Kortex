// 绑定总览只读（R14-c 一等面一期最小壳：字段↔列绑定投影表 + 块×节点矩阵流程轴空态说明；
// 矩阵编辑语义单一落点深链流程画布——R14-d，流程域接入前节点轴为空）。
import { Empty, KeyCap, Panel, Tag } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  table: { width: "100%", borderCollapse: "collapse" as const, fontSize: 12.5 },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontWeight: 400,
    padding: "6px 10px",
    textAlign: "left" as const,
  },
  td: {
    borderBottom: "1px solid var(--kx-border)",
    color: "var(--kx-fg)",
    padding: "6px 10px",
  },
  unbound: { color: "var(--kx-danger)" },
  note: { color: "var(--kx-fg-muted)", fontSize: 12.5, marginTop: 12 },
  headRow: { alignItems: "center", display: "flex", gap: 12, marginBottom: 12 },
});

export interface BindingOverviewProps {
  fields: readonly {
    fieldKey: string;
    label: string;
    widget: string;
    parentFieldKey?: string | null;
    deprecated?: boolean;
  }[];
  bindings: readonly { fieldKey: string; tableName: string; columnName: string }[];
  onOpenDesigner: () => void;
}

export function BindingOverview({ fields, bindings, onOpenDesigner }: BindingOverviewProps) {
  const { t } = useTranslation();
  const boundOf = new Map(bindings.map((binding) => [binding.fieldKey, binding]));
  const leaves = fields.filter((field) => field.widget !== "subtable" && field.deprecated !== true);
  const unbound = leaves.filter((field) => !boundOf.has(field.fieldKey));
  const subtableKeys = new Set(
    fields.filter((f) => f.widget === "subtable").map((f) => f.fieldKey),
  );
  return (
    <Panel
      title={t("modeling.bindingTitle")}
      actions={
        unbound.length === 0 ? (
          <Tag tone="success" dot>
            {t("modeling.bindingComplete")}
          </Tag>
        ) : (
          <Tag tone="warning" dot>
            {t("modeling.bindingUnboundCount")} {unbound.length}
          </Tag>
        )
      }
    >
      {fields.length === 0 ? (
        <Empty
          text={t("modeling.hintNoForm")}
          action={
            <button type="button" onClick={onOpenDesigner} style={linkButton}>
              {t("modeling.wizardActionFormList")}
            </button>
          }
        />
      ) : (
        <>
          <table {...stylex.props(styles.table)}>
            <thead>
              <tr>
                <th {...stylex.props(styles.th)}>{t("modeling.bindingField")}</th>
                <th {...stylex.props(styles.th)}>{t("modeling.bindingTable")}</th>
                <th {...stylex.props(styles.th)}>{t("modeling.bindingColumn")}</th>
              </tr>
            </thead>
            <tbody>
              {leaves.map((field) => {
                const bound = boundOf.get(field.fieldKey);
                const owner =
                  field.parentFieldKey != null && subtableKeys.has(field.parentFieldKey);
                return (
                  <tr key={`${field.parentFieldKey ?? "root"}/${field.fieldKey}`}>
                    <td {...stylex.props(styles.td)}>
                      {owner && (
                        <span style={{ color: "var(--kx-fg-muted)" }}>
                          {field.parentFieldKey}.{" "}
                        </span>
                      )}
                      {field.label} <KeyCap>{field.fieldKey}</KeyCap>
                    </td>
                    <td {...stylex.props(styles.td, bound === undefined && styles.unbound)}>
                      {bound?.tableName ?? t("modeling.bindingUnbound")}
                    </td>
                    <td {...stylex.props(styles.td, bound === undefined && styles.unbound)}>
                      {bound?.columnName ?? "—"}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          <div {...stylex.props(styles.note)}>{t("modeling.bindingFlowEmpty")}</div>
        </>
      )}
    </Panel>
  );
}

const linkButton = {
  backgroundColor: "transparent",
  borderStyle: "none",
  color: "var(--kx-primary)",
  cursor: "pointer",
  fontFamily: "var(--kx-font-sans)",
  fontSize: 12.5,
  padding: 0,
  textDecoration: "underline",
} as const;
