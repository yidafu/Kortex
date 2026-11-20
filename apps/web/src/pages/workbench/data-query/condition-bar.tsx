// 动态条件条（§2-10 data-query 条件条状态机：ConditionDraft 编辑态 / applied 应用态分离；
// 值控件随 dataType×算子矩阵切换——原仓 filter-bar / filter-value-editor 同名形态承接）。
import type { DataSchemaColumn } from "../runtime-client";
import { Button, Input, Select } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import {
  familyOf,
  opsForDataType,
  requiredArityOf,
  toContractCondition,
  validateDraftCondition,
  type ConditionDraft,
  type RowOp,
} from "./ops-matrix";

const styles = stylex.create({
  wrap: { display: "flex", flexDirection: "column", gap: 8 },
  row: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  field: { width: 200 },
  op: { width: 130 },
  value: { width: 180 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  toolbar: { alignItems: "center", display: "flex", gap: 8 },
});

const OP_LABEL_KEY: Record<RowOp, string> = {
  EQ: "workbench.dataQuery.opEq",
  NE: "workbench.dataQuery.opNe",
  CONTAINS: "workbench.dataQuery.opContains",
  GT: "workbench.dataQuery.opGt",
  GE: "workbench.dataQuery.opGe",
  LT: "workbench.dataQuery.opLt",
  LE: "workbench.dataQuery.opLe",
  BETWEEN: "workbench.dataQuery.opBetween",
  IN: "workbench.dataQuery.opIn",
  HAS_ANY: "workbench.dataQuery.opHasAny",
};

export function ConditionBar(props: {
  columns: readonly DataSchemaColumn[];
  draft: readonly ConditionDraft[];
  onDraftChange: (rows: readonly ConditionDraft[]) => void;
  applied: readonly ConditionDraft[];
  onApply: (rows: readonly import("../runtime-client").DataRowCondition[]) => void;
  onReset: () => void;
}) {
  const { t } = useTranslation();
  const { columns, draft, onDraftChange, onApply, onReset } = props;
  const queryableColumns = columns.filter((column) => column.queryable !== false);

  const updateRow = (index: number, patch: Partial<ConditionDraft>) => {
    onDraftChange(draft.map((row, i) => (i === index ? { ...row, ...patch } : row)));
  };
  const removeRow = (index: number) => {
    onDraftChange(draft.filter((_, i) => i !== index));
  };
  const addRow = () => {
    const first = queryableColumns[0];
    onDraftChange([
      ...draft,
      {
        field: first?.columnName ?? "",
        op: opsForDataType(first?.dataType ?? "string")[0] ?? "EQ",
        values: [""],
      },
    ]);
  };

  const rowErrors = draft.map((row) => {
    const column = columns.find((entry) => entry.columnName === row.field);
    return validateDraftCondition(
      row,
      column !== undefined && column.queryable !== false,
      opsForDataType(column?.dataType ?? "string"),
    );
  });
  const hasError = rowErrors.some((error) => error !== null);

  const apply = () => {
    if (hasError) return;
    onApply(draft.map(toContractCondition));
  };

  return (
    <div {...stylex.props(styles.wrap)}>
      {draft.map((row, index) => {
        const column = columns.find((entry) => entry.columnName === row.field);
        const ops = opsForDataType(column?.dataType ?? "string");
        const arity = requiredArityOf(row.op);
        const rowError = rowErrors[index];
        return (
          <div key={index} {...stylex.props(styles.row)}>
            <div {...stylex.props(styles.field)}>
              <Select
                value={row.field}
                onChange={(value) => {
                  const nextColumn = columns.find((entry) => entry.columnName === value);
                  const nextOps = opsForDataType(nextColumn?.dataType ?? "string");
                  updateRow(index, {
                    field: value,
                    op: nextOps.includes(row.op) ? row.op : (nextOps[0] ?? "EQ"),
                  });
                }}
                options={queryableColumns.map((entry) => ({
                  value: entry.columnName,
                  label: entry.label ?? entry.columnName,
                }))}
                size="sm"
                ariaLabel={t("workbench.dataQuery.conditionField")}
              />
            </div>
            <Select
              value={row.op}
              onChange={(value) => updateRow(index, { op: value as RowOp })}
              options={ops.map((op) => ({ value: op, label: t(OP_LABEL_KEY[op]) }))}
              size="sm"
              ariaLabel={t("workbench.dataQuery.conditionOp")}
            />
            {arity === 2 ? (
              <>
                <div {...stylex.props(styles.value)}>
                  <Input
                    value={row.values[0] ?? ""}
                    onChange={(value) => updateRow(index, { values: [value, row.values[1] ?? ""] })}
                    size="sm"
                    placeholder={t("workbench.dataQuery.conditionValue")}
                    ariaLabel={`${t("workbench.dataQuery.conditionValue")} 1`}
                  />
                </div>
                <div {...stylex.props(styles.value)}>
                  <Input
                    value={row.values[1] ?? ""}
                    onChange={(value) => updateRow(index, { values: [row.values[0] ?? "", value] })}
                    size="sm"
                    placeholder={t("workbench.dataQuery.conditionValue")}
                    ariaLabel={`${t("workbench.dataQuery.conditionValue")} 2`}
                  />
                </div>
              </>
            ) : (
              <div {...stylex.props(styles.value)}>
                <Input
                  value={row.values[0] ?? ""}
                  onChange={(value) => updateRow(index, { values: [value] })}
                  size="sm"
                  placeholder={
                    row.op === "IN" || row.op === "HAS_ANY"
                      ? t("workbench.dataQuery.opIn")
                      : t("workbench.dataQuery.conditionValue")
                  }
                  ariaLabel={t("workbench.dataQuery.conditionValue")}
                />
              </div>
            )}
            <Button size="sm" variant="ghost" onClick={() => removeRow(index)}>
              ×
            </Button>
            {rowError !== null ? (
              <span {...stylex.props(styles.error)}>
                {rowError === "opMismatch"
                  ? `${t(OP_LABEL_KEY[row.op])} × ${familyOf(column?.dataType ?? "string")}`
                  : t(`workbench.dataQuery.${rowError}`)}
              </span>
            ) : null}
          </div>
        );
      })}
      <div {...stylex.props(styles.toolbar)}>
        <Button size="sm" onClick={addRow} disabled={queryableColumns.length === 0}>
          {t("workbench.dataQuery.conditionAdd")}
        </Button>
        <Button size="sm" variant="primary" onClick={apply} disabled={hasError}>
          {t("workbench.dataQuery.apply")}
        </Button>
        <Button size="sm" onClick={onReset}>
          {t("workbench.dataQuery.resetting")}
        </Button>
        {props.applied.length > 0 ? (
          <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>
            {t("workbench.dataQuery.conditionTitle")}: {props.applied.length}
          </span>
        ) : null}
      </div>
    </div>
  );
}
