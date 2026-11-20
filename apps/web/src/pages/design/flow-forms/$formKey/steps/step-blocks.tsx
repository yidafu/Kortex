// 步③ 表单块（R15 一期口径——块编辑主入口 = 既有表单设计器；工作台呈现块目录 + 字段行只读 +
// 深链精修。字段行来自 GET /forms/{formKey}/fields（groupName ↔ blockKey 归属，R13 块模型）。
import { Empty, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useFormFields, type FlowFormDetail } from "../../api";
import { readinessMap } from "../../session";

const styles = stylex.create({
  banner: {
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
  head: { alignItems: "center", display: "flex", gap: 10, marginBottom: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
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
  blocks: { display: "flex", flexDirection: "column", gap: 12 },
});

export function StepBlocks({
  formKey,
  detail,
  onOpenDesigner,
}: {
  formKey: string;
  detail: FlowFormDetail;
  onOpenDesigner: () => void;
}) {
  const { t } = useTranslation();
  const fields = useFormFields(formKey, true);
  const readiness = readinessMap(detail.readiness);
  const step3 = readiness["3"];
  const blocks = [...detail.blocks].sort((a, b) => a.sortNo - b.sortNo);
  const blockKeys = new Set(blocks.map((block) => block.blockKey));
  const rows = fields.data ?? [];
  const fieldsOf = (blockKey: string) =>
    rows.filter((row) => row.groupName === blockKey && row.deprecated !== true);
  const ungrouped = rows.filter(
    (row) =>
      (row.groupName === null || row.groupName === undefined || !blockKeys.has(row.groupName)) &&
      row.deprecated !== true,
  );

  return (
    <div>
      {!step3.ready && (
        <div {...stylex.props(styles.banner)}>
          {t("flowForms.stepNotReady", { reason: step3.reason })}
        </div>
      )}
      <div {...stylex.props(styles.head)}>
        <span {...stylex.props(styles.muted)}>{t("flowForms.s3RefineHint")}</span>
        <div {...stylex.props(styles.spacer)} />
        <button type="button" {...stylex.props(styles.link)} onClick={onOpenDesigner}>
          {t("flowForms.s3Refine")} →
        </button>
      </div>
      {blocks.length === 0 ? (
        <Empty text={t("flowForms.s3NoBlocks")} />
      ) : (
        <div {...stylex.props(styles.blocks)}>
          {blocks.map((block) => {
            const blockFields = fieldsOf(block.blockKey);
            return (
              <Panel
                key={block.blockKey}
                title={block.title}
                hint={block.blockKey}
                actions={
                  <Tag tone="violet">{`${blockFields.length} ${t("flowForms.s3Fields")}`}</Tag>
                }
              >
                <table {...stylex.props(styles.table)}>
                  <thead>
                    <tr>
                      <th {...stylex.props(styles.th)}>{t("flowForms.colFieldKey")}</th>
                      <th {...stylex.props(styles.th)}>{t("flowForms.colLabel")}</th>
                      <th {...stylex.props(styles.th)}>{t("flowForms.colWidget")}</th>
                      <th {...stylex.props(styles.th)}>{t("flowForms.colDataType")}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {blockFields.map((row) => (
                      <tr key={row.fieldKey}>
                        <td {...stylex.props(styles.td, styles.mono)}>{row.fieldKey}</td>
                        <td {...stylex.props(styles.td)}>{row.label}</td>
                        <td {...stylex.props(styles.td, styles.mono)}>{row.widget}</td>
                        <td {...stylex.props(styles.td, styles.mono)}>{row.dataType}</td>
                      </tr>
                    ))}
                    {blockFields.length === 0 && (
                      <tr>
                        <td colSpan={4} {...stylex.props(styles.td, styles.muted)}>
                          {t("flowForms.issueEmpty")}
                        </td>
                      </tr>
                    )}
                  </tbody>
                </table>
              </Panel>
            );
          })}
          {ungrouped.length > 0 && (
            <Panel title={t("flowForms.s3Ungrouped")}>
              <table {...stylex.props(styles.table)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colFieldKey")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colLabel")}</th>
                    <th {...stylex.props(styles.th)}>{t("flowForms.colWidget")}</th>
                  </tr>
                </thead>
                <tbody>
                  {ungrouped.map((row) => (
                    <tr key={row.fieldKey}>
                      <td {...stylex.props(styles.td, styles.mono)}>{row.fieldKey}</td>
                      <td {...stylex.props(styles.td)}>{row.label}</td>
                      <td {...stylex.props(styles.td, styles.mono)}>{row.widget}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Panel>
          )}
        </div>
      )}
    </div>
  );
}
