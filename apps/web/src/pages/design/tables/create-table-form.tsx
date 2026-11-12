import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useForm } from "@tanstack/react-form";
import { useTranslation } from "react-i18next";
import { useTableMutations } from "./api";
import type { PgColumnType, PgColumnDef, TableRole } from "./wire-types";

// 新建草稿表（TanStack Form——表单状态机唯一选型，AGENTS 规则 8；列数组字段经 field api push/remove）。

const styles = stylex.create({
  overlay: {
    alignItems: "center",
    backgroundColor: "color-mix(in srgb, var(--kx-fg) 20%, transparent)",
    display: "flex",
    justifyContent: "center",
    position: "fixed",
    inset: 0,
    zIndex: 40,
  },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 12,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-pop)",
    display: "flex",
    flexDirection: "column",
    gap: 10,
    maxHeight: "80vh",
    maxWidth: 720,
    overflowY: "auto",
    padding: 16,
    width: "90vw",
  },
  title: {
    fontSize: 14,
    fontWeight: 600,
  },
  row: {
    alignItems: "center",
    display: "flex",
    gap: 8,
  },
  label: {
    color: "var(--kx-fg-muted)",
    flex: "none",
    fontSize: 12,
    width: 72,
  },
  input: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border-2)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    flex: 1,
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    height: 28,
    paddingInline: 8,
  },
  inputMono: {
    fontFamily: "var(--kx-font-mono)",
  },
  inputNum: {
    width: 72,
  },
  error: {
    color: "var(--kx-danger)",
    fontSize: 12,
  },
  actions: {
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
  },
  btn: {
    alignItems: "center",
    borderColor: "var(--kx-border-2)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    backgroundColor: "var(--kx-surface)",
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
  columnRow: {
    alignItems: "center",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    display: "flex",
    gap: 6,
    paddingBottom: 8,
    paddingTop: 8,
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "6px 8px",
  },
});

const COLUMN_TYPES: PgColumnType[] = [
  "varchar",
  "text",
  "smallint",
  "int",
  "bigint",
  "decimal",
  "boolean",
  "date",
  "timestamp",
  "timestamptz",
  "jsonb",
];

const ROLES: TableRole[] = ["MAIN", "SUB", "ASSOC", "MANAGED"];

interface ColumnFormValue {
  columnName: string;
  columnType: PgColumnType;
  length: string;
  precision: string;
  scale: string;
  nullable: boolean;
  comment: string;
}

const emptyColumn = (): ColumnFormValue => ({
  columnName: "",
  columnType: "varchar",
  length: "64",
  precision: "20",
  scale: "6",
  nullable: true,
  comment: "",
});

export function CreateTableDialog({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  const { create } = useTableMutations();
  const [error, setError] = useState<string | null>(null);

  const form = useForm({
    defaultValues: {
      tableName: "",
      displayName: "",
      role: "MAIN" as TableRole,
      columns: [emptyColumn()],
    },
    onSubmit: async ({ value }) => {
      setError(null);
      const columns = value.columns.map((col): PgColumnDef => ({
        columnName: col.columnName,
        columnType: col.columnType,
        length: col.columnType === "varchar" ? Number(col.length) : null,
        precision: col.columnType === "decimal" ? Number(col.precision) : null,
        scale: col.columnType === "decimal" ? Number(col.scale) : null,
        nullable: col.nullable,
        comment: col.comment === "" ? null : col.comment,
      }));
      try {
        await create.mutateAsync({
          tableName: value.tableName,
          displayName: value.displayName === "" ? null : value.displayName,
          role: value.role,
          columns,
          indexes: [],
        });
        onClose();
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e));
      }
    },
  });

  return (
    <div {...stylex.props(styles.overlay)} role="dialog" aria-label={t("tables.btnCreate")}>
      <div {...stylex.props(styles.card)}>
        <span {...stylex.props(styles.title)}>{t("tables.btnCreate")}</span>
        <form
          onSubmit={(event) => {
            event.preventDefault();
            void form.handleSubmit();
          }}
        >
          <form.Field name="tableName">
            {(field) => (
              <div {...stylex.props(styles.row)}>
                <span {...stylex.props(styles.label)}>{t("tables.colTable")}</span>
                <input
                  {...stylex.props(styles.input, styles.inputMono)}
                  value={field.state.value}
                  onChange={(e) => {
                    void field.handleChange(e.target.value);
                  }}
                  placeholder="wo_ 前缀 snake_case"
                />
              </div>
            )}
          </form.Field>
          <form.Field name="displayName">
            {(field) => (
              <div {...stylex.props(styles.row)}>
                <span {...stylex.props(styles.label)}>{t("tables.colDisplay")}</span>
                <input
                  {...stylex.props(styles.input)}
                  value={field.state.value}
                  onChange={(e) => {
                    void field.handleChange(e.target.value);
                  }}
                />
              </div>
            )}
          </form.Field>
          <form.Field name="role">
            {(field) => (
              <div {...stylex.props(styles.row)}>
                <span {...stylex.props(styles.label)}>{t("tables.colRole")}</span>
                <select
                  {...stylex.props(styles.input)}
                  value={field.state.value}
                  onChange={(e) => {
                    void field.handleChange(e.target.value as TableRole);
                  }}
                >
                  {ROLES.map((role) => (
                    <option key={role} value={role}>
                      {role}
                    </option>
                  ))}
                </select>
              </div>
            )}
          </form.Field>
          <form.Field name="columns">
            {(columnsField) => (
              <div>
                {columnsField.state.value.map((_, index) => (
                  <form.Field key={index} name={`columns[${index}]` as const}>
                    {(field) => (
                      <div {...stylex.props(styles.columnRow)}>
                        <form.Subscribe
                          selector={(state) => state.values.columns[index]?.columnName ?? ""}
                        >
                          {() => (
                            <input
                              {...stylex.props(styles.input, styles.inputMono)}
                              aria-label="columnName"
                              value={field.state.value.columnName}
                              onChange={(e) => {
                                void field.setValue({
                                  ...field.state.value,
                                  columnName: e.target.value,
                                });
                              }}
                              placeholder="列名"
                            />
                          )}
                        </form.Subscribe>
                        <select
                          {...stylex.props(styles.input)}
                          aria-label="columnType"
                          value={field.state.value.columnType}
                          onChange={(e) => {
                            void field.setValue({
                              ...field.state.value,
                              columnType: e.target.value as PgColumnType,
                            });
                          }}
                        >
                          {COLUMN_TYPES.map((type) => (
                            <option key={type} value={type}>
                              {type}
                            </option>
                          ))}
                        </select>
                        {field.state.value.columnType === "varchar" && (
                          <input
                            {...stylex.props(styles.input, styles.inputNum, styles.inputMono)}
                            aria-label="length"
                            value={field.state.value.length}
                            onChange={(e) => {
                              void field.setValue({ ...field.state.value, length: e.target.value });
                            }}
                            placeholder="64"
                          />
                        )}
                        {field.state.value.columnType === "decimal" && (
                          <>
                            <input
                              {...stylex.props(styles.input, styles.inputNum, styles.inputMono)}
                              aria-label="precision"
                              value={field.state.value.precision}
                              onChange={(e) => {
                                void field.setValue({
                                  ...field.state.value,
                                  precision: e.target.value,
                                });
                              }}
                            />
                            <input
                              {...stylex.props(styles.input, styles.inputNum, styles.inputMono)}
                              aria-label="scale"
                              value={field.state.value.scale}
                              onChange={(e) => {
                                void field.setValue({
                                  ...field.state.value,
                                  scale: e.target.value,
                                });
                              }}
                            />
                          </>
                        )}
                        <label>
                          <input
                            type="checkbox"
                            checked={field.state.value.nullable}
                            onChange={(e) => {
                              void field.setValue({
                                ...field.state.value,
                                nullable: e.target.checked,
                              });
                            }}
                          />
                          可空
                        </label>
                        <input
                          {...stylex.props(styles.input)}
                          aria-label="comment"
                          value={field.state.value.comment}
                          onChange={(e) => {
                            void field.setValue({ ...field.state.value, comment: e.target.value });
                          }}
                          placeholder="注释"
                        />
                        {columnsField.state.value.length > 1 && (
                          <button
                            type="button"
                            {...stylex.props(styles.btn)}
                            onClick={() => {
                              void columnsField.removeValue(index);
                            }}
                          >
                            −
                          </button>
                        )}
                      </div>
                    )}
                  </form.Field>
                ))}
                <button
                  type="button"
                  {...stylex.props(styles.btn)}
                  onClick={() => {
                    void columnsField.pushValue(emptyColumn());
                  }}
                >
                  + 增列
                </button>
              </div>
            )}
          </form.Field>
          <div {...stylex.props(styles.note)}>{t("tables.hintWhitelist")}</div>
          {error !== null && <div {...stylex.props(styles.error)}>{error}</div>}
          <div {...stylex.props(styles.actions)}>
            <button type="button" {...stylex.props(styles.btn)} onClick={onClose}>
              {t("tables.btnCancel")}
            </button>
            <button
              type="submit"
              {...stylex.props(styles.btn, styles.btnPrimary)}
              disabled={create.isPending}
            >
              {t("tables.btnCreate")}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
