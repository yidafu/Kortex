// 步① 表结构（R15 §11.3① 三栏——左=表资产池〔搜索 / 新建表 / 建表与变更回跳卡〕；
// 中=表结构就绪卡〔选中表就绪态 + 列数/版本/drift tiles + R6 note + 变更回跳链〕；
// 右=本步达标 + 列预览（列名 / 类型 / 说明）。本步不建表列——表结构是独立资产，只消费
// ACTIVE 表与结构版本；建表/审核深链数据表建模器（?from=flowform 回跳语义挂账 tables 批）。
import { Button, Input, KeyCap, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useTable, useTables } from "../../../tables/api";
import { readinessMap } from "../../session";
import type { FlowFormDetail } from "../../api";
import { RailEmpty, RailRow, ReadinessCard, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

const styles = stylex.create({
  chainRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  chainStep: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    fontSize: 12,
    padding: "3px 10px",
  },
  chips: { alignItems: "center", display: "flex", gap: 6 },
  columns: { display: "flex", flexDirection: "column", gap: 2 },
  columnRow: {
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 2,
    padding: "7px 2px",
  },
  columnHead: { alignItems: "center", display: "flex", gap: 6, minWidth: 0 },
  columnName: {
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  columnType: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    marginLeft: "auto",
  },
  columnComment: { color: "var(--kx-fg-muted)", fontSize: 11.5, lineHeight: 1.5 },
  headCard: {
    alignItems: "center",
    display: "flex",
    gap: 12,
    minWidth: 0,
  },
  headTitle: { display: "flex", flexDirection: "column", gap: 2, minWidth: 0 },
  headName: { fontSize: 16, fontWeight: 600, margin: 0 },
  headSub: {
    color: "var(--kx-fg-muted)",
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12,
    gap: 6,
  },
  tileValueText: { fontSize: 13, fontWeight: 600, wordBreak: "break-all" },
  meta: { color: "var(--kx-fg-muted)", fontSize: 12 },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  noteBanner: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.6,
    padding: "8px 10px",
  },
  disabledRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    opacity: 0.62,
    padding: "8px 4px",
  },
  roleChip: { marginLeft: "auto" },
  searchRow: { marginBottom: 8 },
  sectionTitle: {
    alignItems: "baseline",
    display: "flex",
    gap: 8,
    marginBottom: 6,
  },
  sectionLabel: { fontSize: 12, fontWeight: 600 },
  sectionHint: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  tiles: {
    display: "grid",
    gap: 8,
    gridTemplateColumns: "repeat(4, minmax(0, 1fr))",
  },
  tile: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 3,
    minWidth: 0,
    padding: "9px 10px",
  },
  tileLabel: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  tileValue: { fontSize: 16, fontWeight: 600, lineHeight: 1.25 },
  emptyBox: {
    alignItems: "center",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "dashed",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    display: "flex",
    flexDirection: "column",
    fontSize: 12.5,
    gap: 8,
    justifyContent: "center",
    minHeight: 240,
    padding: 24,
    textAlign: "center",
  },
  footer: { alignItems: "center", display: "flex", gap: 10, paddingTop: 4 },
  spacer: { flex: 1 },
});

export function StepStructure({
  detail,
  onGoTables,
  onCreateTable,
  onNext,
}: {
  detail: FlowFormDetail;
  onGoTables: () => void;
  onCreateTable: () => void;
  onNext?: () => void;
}) {
  const { t } = useTranslation();
  const tables = useTables();
  // 默认选中本表单表组主表——就绪卡直呈「本表单的表结构就绪态」（步骤名的语义承载）
  const [selected, setSelected] = useState<string | null>(
    () => detail.tableGroup.tables.find((row) => row.role === "MAIN")?.tableName ?? null,
  );
  const [keyword, setKeyword] = useState("");
  const tableDetail = useTable(selected);
  const readiness = readinessMap(detail.readiness);
  const step1 = readiness["1"];
  const rows = tables.data ?? [];
  const keywordTrimmed = keyword.trim().toLowerCase();
  const filtered =
    keywordTrimmed === ""
      ? rows
      : rows.filter(
          (row) =>
            row.tableName.toLowerCase().includes(keywordTrimmed) ||
            (row.displayName ?? "").toLowerCase().includes(keywordTrimmed),
        );
  const columns = tableDetail.data?.columns ?? [];
  const groupRoleOf = (tableName: string) =>
    detail.tableGroup.tables.find((row) => row.tableName === tableName)?.role ?? null;
  const owner = tableDetail.data?.ownerFormKey ?? null;
  const ownerSelf = owner !== null && owner === detail.summary.formKey;
  const activeCount = rows.filter((row) => row.status === "ACTIVE").length;
  const mainRow = detail.tableGroup.tables.find((row) => row.role === "MAIN");
  const tablesLoading = tables.isLoading;

  const checks = [
    {
      label: t("flowForms.s1CheckActive"),
      state: tablesLoading
        ? ("warn" as const)
        : activeCount > 0
          ? ("ok" as const)
          : ("bad" as const),
      hint: tablesLoading
        ? t("flowForms.s1Loading")
        : t("flowForms.s1CheckActiveHint", { count: activeCount }),
    },
    {
      label: t("flowForms.s1CheckMain"),
      state: mainRow !== undefined ? ("ok" as const) : ("bad" as const),
      hint:
        mainRow !== undefined
          ? `${mainRow.displayName ?? mainRow.tableName} · ${mainRow.tableName}`
          : t("flowForms.s1CheckMainHint"),
    },
    {
      label: t("flowForms.s1CheckDrift"),
      state: tableDetail.isLoading
        ? ("warn" as const)
        : tableDetail.data?.driftStatus === "DRIFT_DETECTED"
          ? ("warn" as const)
          : ("ok" as const),
      hint: tableDetail.isLoading
        ? t("flowForms.s1Loading")
        : (tableDetail.data?.driftStatus ?? t("flowForms.s1CheckDriftHint")),
    },
  ];

  const left = (
    <>
      <Panel
        title={t("flowForms.s1Assets")}
        hint={t("flowForms.s1AssetsHint", { count: activeCount })}
        actions={
          <Button size="sm" variant="primary" onClick={onCreateTable}>
            ＋ {t("flowForms.s1CreateTable")}
          </Button>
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
        {rows.length === 0 ? (
          <RailEmpty text={t("flowForms.s1NoTables")} />
        ) : filtered.length === 0 ? (
          <RailEmpty text={t("flowForms.s1SearchEmpty")} />
        ) : (
          <div>
            {filtered.map((entry) => {
              const draft = entry.status !== "ACTIVE";
              if (draft) {
                return (
                  <div
                    key={entry.tableName}
                    {...stylex.props(styles.disabledRow)}
                    title={t("flowForms.s1DraftHint")}
                  >
                    <span {...stylex.props(styles.mono)}>{entry.tableName}</span>
                    <Tag tone="muted">{entry.status}</Tag>
                    <span style={{ marginLeft: "auto" }}>{t("flowForms.s1DraftShort")}</span>
                  </div>
                );
              }
              return (
                <RailRow
                  key={entry.tableName}
                  title={entry.displayName ?? entry.tableName}
                  sub={`${entry.tableName} · v${entry.currentStructureVersion}`}
                  active={selected === entry.tableName}
                  meta={
                    <Tag tone="success" dot>
                      ACTIVE
                    </Tag>
                  }
                  onClick={() => {
                    setSelected(entry.tableName);
                  }}
                />
              );
            })}
          </div>
        )}
      </Panel>
      <Panel title={t("flowForms.s1GoTablesCard")}>
        <div {...stylex.props(styles.meta)}>{t("flowForms.s1IndependentNote")}</div>
        <div style={{ marginTop: 10 }}>
          <Button size="sm" onClick={onGoTables}>
            {t("flowForms.s1GoTables")} →
          </Button>
        </div>
      </Panel>
    </>
  );

  const center = (
    <>
      <StepIntro
        step={1}
        title={t("flowForms.s1Title")}
        description={t("flowForms.s1Purpose")}
        actions={
          <Button size="sm" onClick={onGoTables}>
            {t("flowForms.s1GoTables")}
          </Button>
        }
      />
      {selected === null ? (
        <Panel title={t("flowForms.s1Ready")}>
          <div {...stylex.props(styles.emptyBox)}>
            <span>{t("flowForms.s1NoTableSelected")}</span>
            <Button size="sm" onClick={onCreateTable}>
              ＋ {t("flowForms.s1CreateTable")}
            </Button>
          </div>
        </Panel>
      ) : (
        <Panel
          title={t("flowForms.s1Ready")}
          hint={selected}
          actions={
            <Tag tone={tableDetail.data?.status === "ACTIVE" ? "success" : "muted"} dot>
              {tableDetail.data == null
                ? t("flowForms.s1Loading")
                : tableDetail.data.status === "ACTIVE"
                  ? t("flowForms.s1Publishable")
                  : String(tableDetail.data.status)}
            </Tag>
          }
        >
          <div {...stylex.props(styles.headCard)}>
            <div {...stylex.props(styles.headTitle)}>
              <h3 {...stylex.props(styles.headName)}>
                {tableDetail.data?.displayName ?? tableDetail.data?.tableName ?? selected}
              </h3>
              <div {...stylex.props(styles.headSub)}>
                <KeyCap tone="muted">{selected}</KeyCap>
                <span>·</span>
                <span>
                  {t("flowForms.s1Owner")}：
                  {owner === null ? "—" : ownerSelf ? t("flowForms.s1OwnerSelf") : owner}
                </span>
                {groupRoleOf(selected) !== null && (
                  <>
                    <span>·</span>
                    <Tag tone="violet">
                      {groupRoleOf(selected) === "MAIN"
                        ? t("flowForms.s2MainCard")
                        : t("flowForms.s2SubCard")}
                    </Tag>
                  </>
                )}
              </div>
            </div>
            <div {...stylex.props(styles.spacer)} />
            <Button size="sm" onClick={onGoTables}>
              {t("flowForms.s1DriftCheck")}
            </Button>
          </div>
          <div {...stylex.props(styles.tiles)}>
            <div {...stylex.props(styles.tile)}>
              <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s1TileColumns")}</span>
              <span {...stylex.props(styles.tileValue)}>{columns.length}</span>
            </div>
            <div {...stylex.props(styles.tile)}>
              <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s1TileVersion")}</span>
              <span {...stylex.props(styles.tileValue)}>
                v{tableDetail.data?.currentStructureVersion ?? "—"}
              </span>
            </div>
            <div {...stylex.props(styles.tile)}>
              <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s1TileDrift")}</span>
              <span {...stylex.props(styles.tileValueText)}>
                {tableDetail.data?.driftStatus ?? "—"}
              </span>
            </div>
            <div {...stylex.props(styles.tile)}>
              <span {...stylex.props(styles.tileLabel)}>{t("flowForms.s1TileRole")}</span>
              <span {...stylex.props(styles.tileValueText)}>{groupRoleOf(selected) ?? "—"}</span>
            </div>
          </div>
          <div {...stylex.props(styles.noteBanner)}>{t("flowForms.s1R6Note")}</div>
          <div>
            <div {...stylex.props(styles.sectionTitle)}>
              <span {...stylex.props(styles.sectionLabel)}>{t("flowForms.s1ChainTitle")}</span>
              <span {...stylex.props(styles.sectionHint)}>{t("flowForms.s1ChainHint")}</span>
            </div>
            <div {...stylex.props(styles.chainRow)}>
              {["s1ChainStep1", "s1ChainStep2", "s1ChainStep3", "s1ChainStep4", "s1ChainStep5"].map(
                (key, index) => (
                  <span key={key} {...stylex.props(styles.chips)}>
                    {index > 0 && <span {...stylex.props(styles.meta)}>→</span>}
                    <span {...stylex.props(styles.chainStep)}>{t(`flowForms.${key}`)}</span>
                  </span>
                ),
              )}
            </div>
          </div>
        </Panel>
      )}
      <div {...stylex.props(styles.footer)}>
        <span {...stylex.props(styles.meta)}>{t("flowForms.s1FooterHint")}</span>
        <div {...stylex.props(styles.spacer)} />
        {onNext !== undefined && (
          <Button variant="primary" size="sm" disabled={!step1.ready} onClick={onNext}>
            {t("flowForms.s1Next")} →
          </Button>
        )}
      </div>
    </>
  );

  const right = (
    <>
      <ReadinessCard ready={step1.ready} reason={step1.reason} checks={checks} />
      <Panel title={t("flowForms.s1Columns")} hint={selected ?? undefined} flush>
        {selected === null ? (
          <div style={{ padding: 12 }} {...stylex.props(styles.meta)}>
            {t("flowForms.s1NoTableSelected")}
          </div>
        ) : (
          <div style={{ padding: "0 12px 8px" }}>
            {columns.length === 0 ? (
              <div style={{ padding: "12px 0" }} {...stylex.props(styles.meta)}>
                {t("flowForms.s1NoColumns")}
              </div>
            ) : (
              <div {...stylex.props(styles.columns)}>
                {columns.map((column) => (
                  <div key={column.columnName} {...stylex.props(styles.columnRow)}>
                    <div {...stylex.props(styles.columnHead)}>
                      <span {...stylex.props(styles.columnName)}>{column.columnName}</span>
                      <span {...stylex.props(styles.columnType)}>
                        {column.columnType}
                        {column.length != null ? `(${column.length})` : ""}
                      </span>
                    </div>
                    <span {...stylex.props(styles.columnComment)}>
                      {column.comment ?? t("flowForms.s1ColumnNoComment")}
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </Panel>
    </>
  );

  return <StepScaffold left={left} center={center} right={right} />;
}
