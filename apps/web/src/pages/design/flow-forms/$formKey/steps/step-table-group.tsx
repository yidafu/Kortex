// 步② 表组与关系（R15 §11.3② 三栏——左=可选表〔搜索 + ACTIVE + owner 占用禁选〕+ 角色口径卡；
// 中=表组卡〔主表置顶 → 子表缩进 → 托管/关联〕+ 关系摘要只读 ER 行 + 底部动作条 pinned；
// 右=表详情〔显示名 / join 配置落卡后可改〕。PUT /flow-forms/{formKey}/table-group
// 全量替换 + versionNo CAS 40902 冲突横幅。CAS 期望值 = 服务端出参 TableGroupView.versionNo
// （空表组 0）；保存成功后按服务端回填的新版本续存（出参缺口曾致前端恒从 0 起、任何二次保存必 40902）。
import { ApiError } from "@kortex/api-client";
import {
  Button,
  Dialog,
  Empty,
  Input,
  KeyCap,
  LinkButton,
  ListRow,
  Panel,
  RowActions,
  Select,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import {
  fetchTableGroup,
  isConflictError,
  isNotImplementedError,
  useTableGroupMutation,
  type FlowFormDetail,
  type TableGroupSave,
} from "../../api";
import { useTable, useTables } from "../../../tables/api";
import { readinessMap } from "../../session";
import { ReadinessCard, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

type SaveTable = TableGroupSave["tables"][number];
type TableEntry = import("@kortex/api-client").components["schemas"]["TableEntry"];
type TableGroupEntry = import("@kortex/api-client").components["schemas"]["TableGroupEntry"];

const styles = stylex.create({
  banner: {
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    padding: "6px 10px",
  },
  errorBanner: { borderColor: "var(--kx-danger)", color: "var(--kx-danger)" },
  fields: { alignItems: "center", display: "flex", gap: 6 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  footer: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 10, paddingTop: 4 },
  formCol: { display: "flex", flexDirection: "column", gap: 6 },
  kvRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    justifyContent: "space-between",
    padding: "5px 0",
  },
  meta: { color: "var(--kx-fg-muted)", fontSize: 12 },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  nameInput: { width: 180 },
  noteBanner: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "8px 10px",
  },
  relRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  searchRow: { marginBottom: 8 },
  spacer: { flex: 1 },
  eligibleCard: {
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 4,
    padding: "8px 9px",
  },
  eligibleHead: { alignItems: "center", display: "flex", gap: 6, minWidth: 0 },
  eligibleName: {
    fontSize: 12.5,
    fontWeight: 600,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  eligibleSub: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  eligibleActions: { alignItems: "center", display: "flex", gap: 10, marginTop: 2 },
  countChip: { color: "var(--kx-fg-muted)", fontSize: 12 },
  roleGuideRow: { alignItems: "flex-start", display: "flex", gap: 8, padding: "5px 0" },
  roleGuideText: { display: "flex", flexDirection: "column", gap: 1, minWidth: 0 },
  roleGuideName: { fontSize: 12.5 },
  roleGuideHint: { color: "var(--kx-fg-muted)", fontSize: 11.5, lineHeight: 1.5 },
  topo: {
    alignItems: "flex-start",
    display: "flex",
    flexDirection: "column",
    gap: 0,
    padding: "4px 2px 2px",
  },
  topoMain: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 32%, transparent)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    gap: 8,
    padding: "8px 12px",
  },
  topoChildren: { display: "flex", flexDirection: "column", gap: 6, marginLeft: 22, marginTop: 6 },
  topoChild: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    gap: 8,
    padding: "6px 10px",
  },
  topoLine: { color: "var(--kx-border-2)", fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  topoAux: { display: "flex", flexWrap: "wrap", gap: 6, marginTop: 10 },
});

/** 服务端表组视图 → 本地可编辑行（投影出参富化段不进保存载荷） */
function toSaveRow(entry: TableGroupEntry): SaveTable {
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
  const navigate = useNavigate();
  const tables = useTables();
  const { save } = useTableGroupMutation(formKey);
  const [rows, setRows] = useState<SaveTable[]>(() => detail.tableGroup.tables.map(toSaveRow));
  // CAS 期望值直接取服务端出参（空表组 = 0）——不再本地自增，重进页面也不会退化回 0
  const [versionNo, setVersionNo] = useState(detail.tableGroup.versionNo ?? 0);
  const [conflict, setConflict] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [dialogTable, setDialogTable] = useState("");
  const [dialogJoin, setDialogJoin] = useState("");
  const [dialogRole, setDialogRole] = useState<"SUB" | "MANAGED" | "ASSOC">("SUB");
  const [keyword, setKeyword] = useState("");
  const [selectedCard, setSelectedCard] = useState<string | null>(
    () => detail.tableGroup.tables.find((row) => row.role === "MAIN")?.tableName ?? null,
  );

  const mainRow = rows.find((row) => row.role === "MAIN") ?? null;
  const step2 = readinessMap(detail.readiness)["2"];
  const selectedTableNames = new Set(rows.map((row) => row.tableName));
  // owner 归一化：后端 explicitNulls=false 省略空值字段，wire 解析后无主表 ownerFormKey 为
  // undefined ≠ null——严格 === null 会把全部无主表滤出（2026-11-25 走查实证：ACTIVE 无主的
  // wo_table_1 可用却报「无可用表」）；绑定完备性同款口径 = form-designer binding.ts ownerOccupied
  const ownerOf = (entry: TableEntry): string | null => entry.ownerFormKey ?? null;
  // 可选表：ACTIVE 全列（发布占用显示 owner 并禁用；草稿占用 = owner 列本空，仅提示不设闸）
  const eligible: TableEntry[] = (tables.data ?? []).filter((entry) => entry.status === "ACTIVE");
  const keywordTrimmed = keyword.trim().toLowerCase();
  const eligibleFiltered =
    keywordTrimmed === ""
      ? eligible
      : eligible.filter(
          (entry) =>
            entry.tableName.toLowerCase().includes(keywordTrimmed) ||
            (entry.displayName ?? "").toLowerCase().includes(keywordTrimmed),
        );
  const dialogTableDef = useTable(dialogTable !== "" ? dialogTable : null);
  const joinOptions = (dialogTableDef.data?.columns ?? []).map((column) => ({
    value: column.columnName,
    label: `${column.columnName}（${column.columnType}）`,
  }));
  // 右栏表详情：选中卡的结构版本 / 状态 / owner（聚合投影优先，缺省回落注册中心清单）
  const selectedEntry = rows.find((row) => row.tableName === selectedCard) ?? null;
  const selectedWire = detail.tableGroup.tables.find((row) => row.tableName === selectedCard);
  const selectedRegistry = (tables.data ?? []).find((entry) => entry.tableName === selectedCard);
  const selectedStatus = selectedWire?.status ?? selectedRegistry?.status ?? null;
  const selectedVersion =
    selectedWire?.structureVersion ?? selectedRegistry?.currentStructureVersion ?? null;
  const selectedOwner = selectedWire?.ownerFormKey ?? selectedRegistry?.ownerFormKey ?? null;
  const selectedDetail = useTable(selectedCard);
  const selectedJoinOptions = (selectedDetail.data?.columns ?? []).map((column) => ({
    value: column.columnName,
    label: `${column.columnName}（${column.columnType}）`,
  }));
  const subsOfMain = rows.filter(
    (row) => row.role === "SUB" && row.parentTableName === mainRow?.tableName,
  );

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
    if (selectedCard === tableName) setSelectedCard(null);
  };

  const patchRow = (tableName: string, patch: Partial<SaveTable>) => {
    setRows((prev) =>
      prev.map((item) => (item.tableName === tableName ? { ...item, ...patch } : item)),
    );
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
          // 保存回参即下一次 CAS 期望值（服务端 next = save.versionNo + 1）
          setVersionNo(view.versionNo ?? versionNo + 1);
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
    setVersionNo(view.versionNo ?? 0);
    setConflict(false);
    setSaveError(null);
  };

  const refresh = () => {
    void fetchTableGroup(formKey).then(refreshFromServer);
  };

  const roleTag = (role: string) =>
    role === "MAIN"
      ? t("flowForms.s2MainCard")
      : role === "SUB"
        ? t("flowForms.s2SubCard")
        : role === "MANAGED"
          ? t("flowForms.s2ManagedCard")
          : t("flowForms.s2AssocCard");

  const checks = [
    {
      label: t("flowForms.s2CheckMain"),
      state:
        rows.filter((row) => row.role === "MAIN").length === 1 ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s2CheckMainHint", {
        count: rows.filter((row) => row.role === "MAIN").length,
      }),
    },
    {
      label: t("flowForms.s2CheckSub"),
      state: rows
        .filter((row) => row.role === "SUB")
        .every(
          (row) => row.parentTableName != null && row.joinColumn != null && row.joinColumn !== "",
        )
        ? ("ok" as const)
        : ("bad" as const),
      hint: t("flowForms.s2CheckSubHint"),
    },
    {
      label: t("flowForms.s2CheckDup"),
      state:
        new Set(rows.map((row) => row.tableName)).size === rows.length
          ? ("ok" as const)
          : ("bad" as const),
      hint: t("flowForms.s2CheckDupHint"),
    },
  ];

  const banner = (
    <>
      {conflict && (
        <div {...stylex.props(styles.banner, styles.errorBanner)}>
          {t("flowForms.s2Conflict")}
          <span style={{ marginLeft: 8 }}>
            <LinkButton onClick={refresh}>{t("flowForms.wbRefresh")}</LinkButton>
          </span>
        </div>
      )}
      {saveError !== null && (
        <div {...stylex.props(styles.banner, styles.errorBanner)}>{saveError}</div>
      )}
    </>
  );

  const left = (
    <>
      <Panel
        title={t("flowForms.s2Eligible")}
        actions={
          <>
            <LinkButton onClick={() => void tables.refetch()}>
              {t("flowForms.wbRefresh")}
            </LinkButton>
            <Button size="sm" onClick={() => void navigate({ to: "/design/tables/new" })}>
              {t("tables.btnCreate")}
            </Button>
          </>
        }
      >
        <div {...stylex.props(styles.searchRow)}>
          <Input
            value={keyword}
            onChange={setKeyword}
            placeholder={t("flowForms.s1Search")}
            ariaLabel={t("flowForms.s1Search")}
          />
        </div>
        {eligible.length === 0 ? (
          <div {...stylex.props(styles.meta)}>{t("flowForms.s2NoEligible")}</div>
        ) : eligibleFiltered.length === 0 ? (
          <div {...stylex.props(styles.meta)}>{t("flowForms.s1SearchEmpty")}</div>
        ) : (
          <div>
            {eligibleFiltered.map((entry) => {
              const taken = selectedTableNames.has(entry.tableName);
              const owner = ownerOf(entry);
              const ownerLocked = owner !== null && owner !== formKey;
              return (
                <div key={entry.tableName} {...stylex.props(styles.eligibleCard)}>
                  <div {...stylex.props(styles.eligibleHead)}>
                    <span {...stylex.props(styles.eligibleName)}>
                      {entry.displayName ?? entry.tableName}
                    </span>
                    {taken ? (
                      <Tag tone="muted">{t("flowForms.s2Selected")}</Tag>
                    ) : ownerLocked ? (
                      <Tag tone="warning">{owner}</Tag>
                    ) : (
                      <Tag tone="success" dot>
                        ACTIVE
                      </Tag>
                    )}
                  </div>
                  <span {...stylex.props(styles.eligibleSub)}>
                    <span>{entry.tableName}</span> · v{entry.currentStructureVersion}
                  </span>
                  {!taken && !ownerLocked && (
                    <div {...stylex.props(styles.eligibleActions)}>
                      <LinkButton
                        disabled={mainRow !== null}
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
                      </LinkButton>
                      <LinkButton
                        disabled={mainRow === null}
                        onClick={() => {
                          setDialogTable(entry.tableName);
                          setDialogJoin("business_key");
                          setDialogRole("SUB");
                          setDialogOpen(true);
                        }}
                      >
                        {t("flowForms.s2AddSub")}
                      </LinkButton>
                      <LinkButton
                        onClick={() => {
                          setDialogTable(entry.tableName);
                          setDialogJoin("business_key");
                          setDialogRole("ASSOC");
                          setDialogOpen(true);
                        }}
                      >
                        {t("flowForms.s2AddAuxShort")}
                      </LinkButton>
                    </div>
                  )}
                  {ownerLocked && (
                    <span {...stylex.props(styles.meta)}>
                      {t("flowForms.s2OwnerLocked", { owner })}
                    </span>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </Panel>
      <Panel title={t("flowForms.s2RoleGuide")} hint={t("flowForms.s2RoleGuideHint")}>
        <div {...stylex.props(styles.formCol)}>
          {[
            ["s2RoleMain", "MAIN", "primary"],
            ["s2RoleSub", "SUB", "violet"],
            ["s2RoleManaged", "MANAGED", "muted"],
            ["s2RoleAssoc", "ASSOC", "muted"],
          ].map(([key, role, tone]) => (
            <div key={key} {...stylex.props(styles.roleGuideRow)}>
              <Tag tone={tone as "primary" | "violet" | "muted"}>{role}</Tag>
              <span {...stylex.props(styles.roleGuideText)}>
                <span {...stylex.props(styles.roleGuideName)}>{t(`flowForms.${key}`)}</span>
              </span>
            </div>
          ))}
          <div {...stylex.props(styles.meta)} style={{ marginTop: 4 }}>
            {t("flowForms.s2RoleGuideNote")}
          </div>
        </div>
      </Panel>
    </>
  );

  const center = (
    <>
      <StepIntro step={2} title={t("flowForms.s2Title")} description={t("flowForms.s2Purpose")} />
      <Panel
        title={t("flowForms.s2GroupTitle")}
        hint={t("flowForms.s2GroupCounts", {
          total: rows.length,
          main: rows.filter((row) => row.role === "MAIN").length,
          sub: rows.filter((row) => row.role === "SUB").length,
          managed: rows.filter((row) => row.role === "MANAGED").length,
          assoc: rows.filter((row) => row.role === "ASSOC").length,
        })}
      >
        {rows.length === 0 ? (
          <Empty text={t("flowForms.s2NoRows")} />
        ) : (
          <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
            {rows.map((row) => (
              <ListRow
                key={row.tableName}
                variant="card"
                containsInteractive
                selected={selectedCard === row.tableName}
                onClick={() => {
                  setSelectedCard(row.tableName);
                }}
                style={{
                  flexWrap: "wrap",
                  ...(row.role === "MAIN" ? { borderColor: "var(--kx-primary)" } : {}),
                  ...(row.role === "SUB" ? { marginLeft: 20 } : {}),
                }}
              >
                <Tag
                  tone={row.role === "MAIN" ? "primary" : row.role === "SUB" ? "violet" : "muted"}
                >
                  {roleTag(row.role)}
                </Tag>
                <KeyCap>{row.tableName}</KeyCap>
                {row.role === "SUB" && (
                  <>
                    <span {...stylex.props(styles.fieldLabel)}>
                      {t("flowForms.s2Parent")}
                      {": "}
                      <span {...stylex.props(styles.mono)}>{row.parentTableName ?? "—"}</span>
                    </span>
                    <span {...stylex.props(styles.fieldLabel)}>
                      {t("flowForms.s2JoinColumn")}
                      {": "}
                      <span {...stylex.props(styles.mono)}>{row.joinColumn ?? "—"}</span>
                    </span>
                  </>
                )}
                <span {...stylex.props(styles.meta)}>{row.displayName ?? "—"}</span>
                <div {...stylex.props(styles.spacer)} />
                <RowActions>
                  <Button
                    size="sm"
                    onClick={() => {
                      removeRow(row.tableName);
                    }}
                  >
                    {t("flowForms.s2Remove")}
                  </Button>
                </RowActions>
              </ListRow>
            ))}
          </div>
        )}
      </Panel>
      <Panel title={t("flowForms.s2TopoTitle")} hint={t("flowForms.s2TopoHint")}>
        {mainRow === null ? (
          <div {...stylex.props(styles.meta)}>{t("flowForms.s2NoRows")}</div>
        ) : (
          <div {...stylex.props(styles.topo)}>
            <div {...stylex.props(styles.topoMain)}>
              <Tag tone="primary">MAIN</Tag>
              <span>{mainRow.displayName ?? mainRow.tableName}</span>
              <span {...stylex.props(styles.mono)}>{mainRow.tableName}</span>
            </div>
            {subsOfMain.length > 0 && (
              <div {...stylex.props(styles.topoChildren)}>
                {subsOfMain.map((sub) => (
                  <div key={sub.tableName} {...stylex.props(styles.topoChild)}>
                    <span {...stylex.props(styles.topoLine)}>└─</span>
                    <Tag tone="violet">SUB</Tag>
                    <span>{sub.displayName ?? sub.tableName}</span>
                    <span {...stylex.props(styles.mono)}>{sub.tableName}</span>
                    <span {...stylex.props(styles.meta)}>
                      {t("flowForms.s2JoinColumn")} {sub.joinColumn ?? "—"}
                    </span>
                  </div>
                ))}
              </div>
            )}
            <div {...stylex.props(styles.topoAux)}>
              {rows
                .filter((row) => row.role === "MANAGED" || row.role === "ASSOC")
                .map((row) => (
                  <span key={row.tableName} {...stylex.props(styles.topoChild)}>
                    <Tag tone="muted">{row.role}</Tag>
                    <span {...stylex.props(styles.mono)}>{row.tableName}</span>
                  </span>
                ))}
            </div>
            <div {...stylex.props(styles.noteBanner)}>{t("flowForms.s2RelNote")}</div>
          </div>
        )}
      </Panel>
    </>
  );

  const centerFooter = (
    <div {...stylex.props(styles.footer)}>
      <span {...stylex.props(styles.meta)}>{t("flowForms.s2Rule")}</span>
      <div {...stylex.props(styles.spacer)} />
      {!formValid && (
        <span {...stylex.props(styles.errorBanner)}>{t("flowForms.s2FormInvalid")}</span>
      )}
      <Button variant="primary" disabled={!formValid || save.isPending} onClick={doSave}>
        {t("flowForms.s2Save")}
      </Button>
    </div>
  );

  const right = (
    <>
      <ReadinessCard
        ready={step2.ready}
        reason={step2.reason}
        checks={checks}
        note={t("flowForms.s2ReadyNote")}
      />
      <Panel
        title={t("flowForms.s2DetailTitle")}
        actions={
          selectedEntry !== null ? (
            <Tag tone="violet">{roleTag(selectedEntry.role)}</Tag>
          ) : undefined
        }
      >
        {selectedEntry === null ? (
          <div {...stylex.props(styles.meta)}>{t("flowForms.s2DetailEmpty")}</div>
        ) : (
          <div {...stylex.props(styles.formCol)}>
            <div {...stylex.props(styles.kvRow)}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.colName")}</span>
              <KeyCap>{selectedEntry.tableName}</KeyCap>
            </div>
            <div {...stylex.props(styles.kvRow)}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2DetailStatus")}</span>
              <Tag tone={selectedStatus === "ACTIVE" ? "success" : "muted"}>
                {selectedStatus ?? "—"}
              </Tag>
            </div>
            <div {...stylex.props(styles.kvRow)}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2DetailVersion")}</span>
              <span {...stylex.props(styles.mono)}>
                {selectedVersion === null ? "—" : `v${selectedVersion}`}
              </span>
            </div>
            <div {...stylex.props(styles.kvRow)}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2DetailOwner")}</span>
              <span {...stylex.props(styles.mono)}>{selectedOwner ?? "—"}</span>
            </div>
            <div {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2DisplayName")}</div>
            <div {...stylex.props(styles.nameInput)}>
              <Input
                value={selectedEntry.displayName ?? ""}
                onChange={(value) => {
                  patchRow(selectedEntry.tableName, { displayName: value });
                }}
                ariaLabel={`${selectedEntry.tableName} ${t("flowForms.s2DisplayName")}`}
              />
            </div>
            {selectedEntry.role === "SUB" && (
              <>
                <div {...stylex.props(styles.fieldLabel)}>
                  {t("flowForms.s2Parent")}
                  {": "}
                  <span {...stylex.props(styles.mono)}>{selectedEntry.parentTableName ?? "—"}</span>
                </div>
                <div {...stylex.props(styles.fieldLabel)}>{t("flowForms.s2JoinColumn")}</div>
                <Select
                  value={selectedEntry.joinColumn ?? ""}
                  onChange={(value) => {
                    patchRow(selectedEntry.tableName, { joinColumn: value === "" ? null : value });
                  }}
                  ariaLabel={t("flowForms.s2PickJoin")}
                  options={selectedJoinOptions}
                  placeholder={t("flowForms.s2JoinDefault")}
                />
                <div {...stylex.props(styles.meta)}>{t("flowForms.s2JoinEditHint")}</div>
              </>
            )}
          </div>
        )}
      </Panel>
    </>
  );

  return (
    <>
      <StepScaffold
        banner={banner}
        left={left}
        center={center}
        centerFooter={centerFooter}
        right={right}
      />
      <Dialog
        open={dialogOpen}
        onOpenChange={(open) => {
          setDialogOpen(open);
          if (!open) setDialogTable("");
        }}
        title={t("flowForms.s2AddToGroup")}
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
    </>
  );
}
