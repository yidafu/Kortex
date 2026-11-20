// 步② 表组与关系（R15 §11.3②——主表恰 1 / 子表 join 选择 / 托管关联标记 / owner 占用禁选；
// PUT /flow-forms/{formKey}/table-group 全量替换 + versionNo CAS 40902 冲突横幅。
// CAS 期望值源缺口注记：TableGroupView 不携带 versionNo（§12.2 模型无此出参），前端本地计数
// 首存 0、成功后自增；失配走 40902 横幅 + 刷新（refetch 仍无该值，后端补出参挂账 R15 批）。
import { ApiError } from "@kortex/api-client";
import { Button, Dialog, Empty, Input, KeyCap, Panel, Select, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  fetchTableGroup,
  isConflictError,
  isNotImplementedError,
  useTableGroupMutation,
  type FlowFormDetail,
  type TableGroupSave,
} from "../../api";
import { useTable, useTables } from "../../../tables/api";

type SaveTable = TableGroupSave["tables"][number];
type TableEntry = import("@kortex/api-client").components["schemas"]["TableEntry"];

const styles = stylex.create({
  banner: {
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
  warnBanner: { borderColor: "var(--kx-warning)" },
  errorBanner: { borderColor: "var(--kx-danger)", color: "var(--kx-danger)" },
  layout: { alignItems: "start", display: "flex", gap: 12, minWidth: 0 },
  leftPanel: { flex: "0 0 300px", minWidth: 0 },
  rightPanel: { display: "flex", flex: "1 1 0%", flexDirection: "column", gap: 8, minWidth: 0 },
  listRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    padding: "6px 4px",
  },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
  cardRow: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    padding: "8px 10px",
  },
  cardMain: { borderColor: "var(--kx-primary)" },
  indent: { marginLeft: 20 },
  fields: { alignItems: "center", display: "flex", gap: 6 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  joinSelect: { width: 160 },
  nameInput: { width: 140 },
  footer: { alignItems: "center", display: "flex", gap: 10, marginTop: 4 },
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
  formCol: { display: "flex", flexDirection: "column", gap: 6 },
});

/** 服务端表组视图 → 本地可编辑行（投影出参富化段不进保存载荷） */
function toSaveRow(
  entry: import("@kortex/api-client").components["schemas"]["TableGroupEntry"],
): SaveTable {
  return {
    tableName: entry.tableName,
    role: entry.role,
    parentTableName: entry.parentTableName ?? null,
    joinColumn: entry.joinColumn ?? null,
    displayName: entry.displayName ?? null,
    sortNo: entry.sortNo,
  };
}

export function StepTableGroup({ formKey, detail }: { formKey: string; detail: FlowFormDetail }) {
  const { t } = useTranslation();
  const tables = useTables();
  const { save } = useTableGroupMutation(formKey);
  const [rows, setRows] = useState<SaveTable[]>(() => detail.tableGroup.tables.map(toSaveRow));
  const [versionNo, setVersionNo] = useState(0);
  const [conflict, setConflict] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [dialogTable, setDialogTable] = useState("");
  const [dialogJoin, setDialogJoin] = useState("");
  const [dialogRole, setDialogRole] = useState<"SUB" | "MANAGED" | "ASSOC">("SUB");

  const mainRow = rows.find((row) => row.role === "MAIN") ?? null;
  const selectedTableNames = new Set(rows.map((row) => row.tableName));
  // 可选表：ACTIVE 且未被其他表单发布占用（owner 提示禁选；草稿占用仅提示——§11.3②）
  const eligible: TableEntry[] = (tables.data ?? []).filter(
    (entry) =>
      entry.status === "ACTIVE" && (entry.ownerFormKey === null || entry.ownerFormKey === formKey),
  );
  const dialogTableDef = useTable(dialogTable !== "" ? dialogTable : null);
  const joinOptions = (dialogTableDef.data?.columns ?? []).map((column) => ({
    value: column.columnName,
    label: `${column.columnName}（${column.columnType}）`,
  }));

  const addEntry = (row: SaveTable) => {
    setRows((prev) =>
      [...prev, { ...row, sortNo: prev.length }].sort((a, b) => {
        const rank = (role: string) => (role === "MAIN" ? 0 : role === "SUB" ? 1 : 2);
        const byRole = rank(a.role) - rank(b.role);
        return byRole !== 0 ? byRole : (a.sortNo ?? 0) - (b.sortNo ?? 0);
      }),
    );
    setConflict(false);
    setSaveError(null);
  };

  const removeRow = (tableName: string) => {
    setRows((prev) => prev.filter((row) => row.tableName !== tableName));
  };

  const formValid =
    rows.filter((row) => row.role === "MAIN").length === 1 &&
    rows
      .filter((row) => row.role === "SUB")
      .every(
        (row) => row.parentTableName !== null && row.joinColumn !== null && row.joinColumn !== "",
      );

  const doSave = () => {
    setConflict(false);
    setSaveError(null);
    save.mutate(
      { tables: rows, versionNo },
      {
        onSuccess: (view) => {
          setRows(view.tables.map(toSaveRow));
          setVersionNo((v) => v + 1);
          toast(t("flowForms.s2Saved"), "success");
        },
        onError: (err) => {
          if (isConflictError(err)) {
            setConflict(true);
          } else if (isNotImplementedError(err)) {
            setSaveError(t("flowForms.notImplementedBanner"));
          } else {
            setSaveError(
              t("flowForms.s2SaveFailed", {
                message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
              }),
            );
          }
        },
      },
    );
  };

  const refreshFromServer = (
    view: import("@kortex/api-client").components["schemas"]["TableGroupView"],
  ) => {
    setRows(view.tables.map(toSaveRow));
    setConflict(false);
    setSaveError(null);
  };

  const refresh = () => {
    void fetchTableGroup(formKey).then(refreshFromServer);
  };

  return (
    <div>
      {conflict && (
        <div {...stylex.props(styles.banner, styles.errorBanner)}>
          {t("flowForms.s2Conflict")}
          <button
            type="button"
            {...stylex.props(styles.link)}
            style={{ marginLeft: 8 }}
            onClick={refresh}
          >
            {t("flowForms.wbRefresh")}
          </button>
        </div>
      )}
      {saveError !== null && (
        <div {...stylex.props(styles.banner, styles.errorBanner)}>{saveError}</div>
      )}
      <div {...stylex.props(styles.layout)}>
        <div {...stylex.props(styles.leftPanel)}>
          <Panel title={t("flowForms.s2Eligible")} hint={t("flowForms.s2Rule")}>
            {eligible.length === 0 && (
              <div {...stylex.props(styles.muted)}>{t("flowForms.s2NoEligible")}</div>
            )}
            {eligible.map((entry) => {
              const taken = selectedTableNames.has(entry.tableName);
              const ownerLocked = entry.ownerFormKey !== null && entry.ownerFormKey !== formKey;
              return (
                <div key={entry.tableName} {...stylex.props(styles.listRow)}>
                  <span {...stylex.props(styles.mono)}>{entry.tableName}</span>
                  <div {...stylex.props(styles.spacer)} />
                  {ownerLocked && (
                    <span {...stylex.props(styles.muted)}>
                      {t("flowForms.s2OwnerLocked", { owner: entry.ownerFormKey })}
                    </span>
                  )}
                  {taken && <Tag tone="muted">{t("flowForms.s2Selected")}</Tag>}
                  {!taken && !ownerLocked && (
                    <span>
                      <button
                        type="button"
                        {...stylex.props(styles.link)}
                        disabled={mainRow !== null}
                        style={{ opacity: mainRow !== null ? 0.5 : 1, marginRight: 8 }}
                        onClick={() => {
                          addEntry({
                            tableName: entry.tableName,
                            role: "MAIN",
                            parentTableName: null,
                            joinColumn: null,
                            displayName: entry.displayName ?? null,
                            sortNo: 0,
                          });
                        }}
                      >
                        {t("flowForms.s2SetMain")}
                      </button>
                      <button
                        type="button"
                        {...stylex.props(styles.link)}
                        disabled={mainRow === null}
                        style={{ opacity: mainRow === null ? 0.5 : 1 }}
                        onClick={() => {
                          setDialogTable(entry.tableName);
                          setDialogJoin("business_key");
                          setDialogRole("SUB");
                          setDialogOpen(true);
                        }}
                      >
                        {t("flowForms.s2AddSub")}
                      </button>
                    </span>
                  )}
                </div>
              );
            })}
          </Panel>
        </div>
        <div {...stylex.props(styles.rightPanel)}>
          {rows.length === 0 && <Empty text={t("flowForms.s2NoEligible")} />}
          {rows.map((row) => (
            <div
              key={row.tableName}
              {...stylex.props(
                styles.cardRow,
                row.role === "MAIN" && styles.cardMain,
                row.role === "SUB" && styles.indent,
              )}
            >
              <Tag tone={row.role === "MAIN" ? "primary" : row.role === "SUB" ? "violet" : "muted"}>
                {row.role === "MAIN"
                  ? t("flowForms.s2MainCard")
                  : row.role === "SUB"
                    ? t("flowForms.s2SubCard")
                    : row.role === "MANAGED"
                      ? t("flowForms.s2ManagedCard")
                      : t("flowForms.s2AssocCard")}
              </Tag>
              <KeyCap>{row.tableName}</KeyCap>
              {row.role === "SUB" && (
                <>
                  <span {...stylex.props(styles.fieldLabel)}>
                    {t("flowForms.s2Parent")}:{" "}
                    <span {...stylex.props(styles.mono)}>{row.parentTableName ?? "—"}</span>
                  </span>
                  <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2JoinColumn")}</span>
                  <span {...stylex.props(styles.mono)}>{row.joinColumn ?? "—"}</span>
                </>
              )}
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2DisplayName")}</span>
              <div {...stylex.props(styles.nameInput)}>
                <Input
                  value={row.displayName ?? ""}
                  onChange={(value) => {
                    setRows((prev) =>
                      prev.map((item) =>
                        item.tableName === row.tableName ? { ...item, displayName: value } : item,
                      ),
                    );
                  }}
                  ariaLabel={`${row.tableName} ${t("flowForms.s2DisplayName")}`}
                />
              </div>
              <div {...stylex.props(styles.spacer)} />
              <Button size="sm" onClick={() => removeRow(row.tableName)}>
                {t("flowForms.s2Remove")}
              </Button>
            </div>
          ))}
          <div {...stylex.props(styles.footer)}>
            <span {...stylex.props(styles.muted)}>{t("flowForms.s2Rule")}</span>
            <div {...stylex.props(styles.spacer)} />
            {!formValid && (
              <span {...stylex.props(styles.errorBanner)}>{t("flowForms.s2FormInvalid")}</span>
            )}
            <Button variant="primary" disabled={!formValid || save.isPending} onClick={doSave}>
              {t("flowForms.s2Save")}
            </Button>
          </div>
        </div>
      </div>

      <Dialog
        open={dialogOpen}
        onOpenChange={(open) => {
          setDialogOpen(open);
          if (!open) setDialogTable("");
        }}
        title={t("flowForms.s2AddSub")}
        hint={dialogTable}
      >
        <div {...stylex.props(styles.formCol)}>
          <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2AuxRole")}</span>
          <Select
            value={dialogRole}
            onChange={(value) => {
              setDialogRole(value as "SUB" | "MANAGED" | "ASSOC");
            }}
            ariaLabel={t("flowForms.s2AuxRole")}
            options={[
              { value: "SUB", label: t("flowForms.s2SubCard") },
              { value: "MANAGED", label: t("flowForms.s2ManagedCard") },
              { value: "ASSOC", label: t("flowForms.s2AssocCard") },
            ]}
          />
          {dialogRole === "SUB" && (
            <>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2PickJoin")}</span>
              <Select
                value={dialogJoin}
                onChange={setDialogJoin}
                ariaLabel={t("flowForms.s2PickJoin")}
                options={joinOptions}
                placeholder={t("flowForms.s2JoinDefault")}
              />
            </>
          )}
          <div {...stylex.props(styles.fields)}>
            <div {...stylex.props(styles.spacer)} />
            <Button
              variant="primary"
              disabled={dialogRole === "SUB" && dialogJoin === ""}
              onClick={() => {
                addEntry({
                  tableName: dialogTable,
                  role: dialogRole,
                  parentTableName: dialogRole === "SUB" ? (mainRow?.tableName ?? null) : null,
                  joinColumn: dialogRole === "SUB" ? dialogJoin : null,
                  displayName: null,
                  sortNo: rows.length,
                });
                setDialogOpen(false);
              }}
            >
              {t("adminMeta.common.create")}
            </Button>
          </div>
        </div>
      </Dialog>
    </div>
  );
}
