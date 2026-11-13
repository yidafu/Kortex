// 语义标记汇总卡（semanticSummary 呈现——deadline/computed 双标记位；M1-R6 消费链）。
import { Empty, KeyCap, Panel } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { semanticSummary, type FieldRow } from "@kortex/form-designer";

const styles = stylex.create({
  row: { alignItems: "center", display: "flex", fontSize: 12.5, gap: 8, padding: "3px 0" },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

export function SemanticMarksCard({
  fields,
}: {
  fields: readonly import("@kortex/form-runtime").FormFieldDef[];
}) {
  const { t } = useTranslation();
  void t;
  const summary = semanticSummary(fields);
  return (
    <Panel title="语义标记" hint="deadline 与 computed 互斥；每表单 ≤1 deadline">
      {summary.deadlines.length === 0 && summary.computed.length === 0 ? (
        <Empty text="无语义标记字段" />
      ) : (
        <div>
          {summary.deadlines.map((row: FieldRow) => (
            <div key={`d/${row.displayKey}`} {...stylex.props(styles.row)}>
              <span {...stylex.props(styles.label)}>截止时间</span>
              <KeyCap tone="warning">{row.displayKey}</KeyCap>
            </div>
          ))}
          {summary.computed.map((row: FieldRow) => (
            <div key={`c/${row.displayKey}`} {...stylex.props(styles.row)}>
              <span {...stylex.props(styles.label)}>计算字段</span>
              <KeyCap tone="primary">{row.displayKey}</KeyCap>
            </div>
          ))}
        </div>
      )}
    </Panel>
  );
}
