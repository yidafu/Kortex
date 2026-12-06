// 步③ 表单块（R15 一期口径——块编辑主入口 = 既有表单设计器；工作台呈现块目录 + 字段行 +
// 深链精修。字段行来自 GET /forms/{formKey}/fields（groupName ↔ blockKey 归属，R13 块模型）。
// 2026-12-02 布局收口：左=块目录（含未分组）+ 中=块卡片 + 右=本步达标 / 字段属性。
import { Button, Empty, KeyCap, ListRow, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useFormFields, type FlowFormDetail } from "../../api";
import { readinessMap } from "../../session";
import { KvRow, RailEmpty, ReadinessCard, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

const styles = stylex.create({
  blockCard: { minWidth: 0 },
  blockHead: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    justifyContent: "space-between",
    paddingBottom: 8,
  },
  blockTitle: { alignItems: "baseline", display: "flex", gap: 8 },
  fieldMain: { display: "flex", flexDirection: "column", gap: 1, minWidth: 0 },
  fieldLabel: { fontSize: 12.5, fontWeight: 500 },
  fieldSub: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  fieldMeta: { alignItems: "center", display: "flex", flexShrink: 0, gap: 6 },
  fieldsBox: { display: "flex", flexDirection: "column", minWidth: 0 },
  footer: { alignItems: "center", display: "flex", gap: 10, paddingTop: 4 },
  meta: { color: "var(--kx-fg-muted)", fontSize: 12 },
  sectionHint: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  spacer: { flex: 1 },
  ungroupedNote: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-warning)",
    fontSize: 12,
    lineHeight: 1.6,
    padding: "7px 9px",
  },
});

export function StepBlocks({
  formKey,
  detail,
  onOpenDesigner,
  onNext,
}: {
  formKey: string;
  detail: FlowFormDetail;
  onOpenDesigner: () => void;
  onNext?: () => void;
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
  const [selectedBlock, setSelectedBlock] = useState<string>("__all__");
  const [selectedFieldKey, setSelectedFieldKey] = useState<string | null>(
    () => rows.find((row) => row.deprecated !== true)?.fieldKey ?? null,
  );
  const visibleBlocks =
    selectedBlock === "__all__"
      ? blocks
      : blocks.filter((block) => block.blockKey === selectedBlock);
  const selectedField =
    rows.find((row) => row.fieldKey === selectedFieldKey) ??
    rows.find((row) => row.deprecated !== true) ??
    null;

  const checks = [
    {
      label: t("flowForms.s3CheckBlocks"),
      state: blocks.length > 0 ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s3CheckBlocksHint", { count: blocks.length }),
    },
    {
      label: t("flowForms.s3CheckFields"),
      state: rows.length > 0 ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s3CheckFieldsHint", { count: rows.length }),
    },
    {
      label: t("flowForms.s3CheckGrouped"),
      state: ungrouped.length === 0 ? ("ok" as const) : ("warn" as const),
      hint:
        ungrouped.length === 0
          ? t("flowForms.s3CheckGroupedOk")
          : t("flowForms.s3CheckGroupedHint", { count: ungrouped.length }),
    },
  ];

  const blockPanel = (blockKey: string, title: string) => {
    const blockFields = fieldsOf(blockKey);
    return (
      <Panel
        key={blockKey}
        title={title}
        hint={blockKey}
        actions={
          <Tag tone="violet">
            {blockFields.length} {t("flowForms.s3Fields")}
          </Tag>
        }
      >
        {blockFields.length === 0 ? (
          <div {...stylex.props(styles.meta)}>{t("flowForms.issueEmpty")}</div>
        ) : (
          <div {...stylex.props(styles.fieldsBox)}>
            {blockFields.map((row) => (
              <ListRow
                key={row.fieldKey}
                selected={selectedFieldKey === row.fieldKey}
                onClick={() => setSelectedFieldKey(row.fieldKey)}
              >
                <span {...stylex.props(styles.fieldMain)}>
                  <span {...stylex.props(styles.fieldLabel)}>{row.label}</span>
                  <span {...stylex.props(styles.fieldSub)}>
                    {row.fieldKey} · {row.dataType}
                  </span>
                </span>
                <span {...stylex.props(styles.fieldMeta)}>
                  {row.required === true && <Tag tone="danger">必填</Tag>}
                  <Tag tone="muted">{row.widget}</Tag>
                  {row.semanticRole != null && <Tag tone="primary">{row.semanticRole}</Tag>}
                </span>
              </ListRow>
            ))}
          </div>
        )}
      </Panel>
    );
  };

  const left = (
    <Panel title={t("flowForms.s3BlockDirectory")} hint={`${blocks.length} / 32`} flush>
      <div style={{ padding: "4px 8px 10px" }}>
        {blocks.length === 0 ? (
          <RailEmpty text={t("flowForms.s3NoBlocks")} />
        ) : (
          <>
            <ListRow
              selected={selectedBlock === "__all__"}
              onClick={() => setSelectedBlock("__all__")}
            >
              <span {...stylex.props(styles.fieldMain)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s3AllBlocks")}</span>
                <span {...stylex.props(styles.fieldSub)}>
                  {blocks.length} {t("flowForms.s3BlocksUnit")} · {rows.length}{" "}
                  {t("flowForms.s3Fields")}
                </span>
              </span>
            </ListRow>
            {blocks.map((block) => {
              const count = fieldsOf(block.blockKey).length;
              return (
                <ListRow
                  key={block.blockKey}
                  selected={selectedBlock === block.blockKey}
                  onClick={() => setSelectedBlock(block.blockKey)}
                >
                  <span {...stylex.props(styles.fieldMain)}>
                    <span {...stylex.props(styles.fieldLabel)}>{block.title}</span>
                    <span {...stylex.props(styles.fieldSub)}>
                      {block.blockKey} · {count} {t("flowForms.s3Fields")}
                    </span>
                  </span>
                  {count === 0 && <Tag tone="warning">空</Tag>}
                </ListRow>
              );
            })}
            {ungrouped.length > 0 && (
              <ListRow
                selected={selectedBlock === "__ungrouped__"}
                onClick={() => setSelectedBlock("__ungrouped__")}
              >
                <span {...stylex.props(styles.fieldMain)}>
                  <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s3Ungrouped")}</span>
                  <span {...stylex.props(styles.fieldSub)}>
                    {ungrouped.length} {t("flowForms.s3Fields")}
                  </span>
                </span>
                <Tag tone="warning">!</Tag>
              </ListRow>
            )}
          </>
        )}
      </div>
    </Panel>
  );

  const center = (
    <>
      <StepIntro
        step={3}
        title={t("flowForms.s3Title")}
        description={t("flowForms.s3RefineHint")}
        actions={
          <Button size="sm" variant="primary" onClick={onOpenDesigner}>
            {t("flowForms.s3Refine")} →
          </Button>
        }
      />
      {blocks.length === 0 && ungrouped.length === 0 ? (
        <Panel title={t("flowForms.s3Title")}>
          <Empty text={t("flowForms.s3NoBlocks")} />
        </Panel>
      ) : selectedBlock === "__ungrouped__" ? (
        <Panel
          title={t("flowForms.s3Ungrouped")}
          actions={<Tag tone="warning">{`${ungrouped.length} ${t("flowForms.s3Fields")}`}</Tag>}
        >
          <div {...stylex.props(styles.ungroupedNote)}>{t("flowForms.s3UngroupedNote")}</div>
          <div {...stylex.props(styles.fieldsBox)}>
            {ungrouped.map((row) => (
              <ListRow
                key={row.fieldKey}
                selected={selectedFieldKey === row.fieldKey}
                onClick={() => setSelectedFieldKey(row.fieldKey)}
              >
                <span {...stylex.props(styles.fieldMain)}>
                  <span {...stylex.props(styles.fieldLabel)}>{row.label}</span>
                  <span {...stylex.props(styles.fieldSub)}>
                    {row.fieldKey} · {row.dataType}
                  </span>
                </span>
              </ListRow>
            ))}
          </div>
        </Panel>
      ) : (
        visibleBlocks.map((block) => blockPanel(block.blockKey, block.title))
      )}
      <div {...stylex.props(styles.footer)}>
        <span {...stylex.props(styles.meta)}>{t("flowForms.s3FooterHint")}</span>
        <div {...stylex.props(styles.spacer)} />
        {onNext !== undefined && (
          <Button variant="primary" size="sm" disabled={!step3.ready} onClick={onNext}>
            {t("flowForms.s3Next")} →
          </Button>
        )}
      </div>
    </>
  );

  const right = (
    <>
      <ReadinessCard ready={step3.ready} reason={step3.reason} checks={checks} />
      <Panel
        title={t("flowForms.s3FieldDetail")}
        actions={
          selectedField !== null ? <Tag tone="muted">{selectedField.widget}</Tag> : undefined
        }
      >
        {selectedField === null ? (
          <div {...stylex.props(styles.meta)}>{t("flowForms.s3FieldDetailEmpty")}</div>
        ) : (
          <>
            <KvRow label={t("flowForms.colLabel")} value={selectedField.label} />
            <KvRow
              label="fieldKey"
              value={<KeyCap tone="muted">{selectedField.fieldKey}</KeyCap>}
            />
            <KvRow
              label={t("flowForms.colDataType")}
              value={
                <span style={{ fontFamily: "var(--kx-font-mono)" }}>{selectedField.dataType}</span>
              }
            />
            <KvRow label={t("flowForms.colWidget")} value={selectedField.widget} />
            <KvRow
              label={t("flowForms.s3Required")}
              value={
                selectedField.required === true ? (
                  <Tag tone="danger">必填</Tag>
                ) : (
                  <span {...stylex.props(styles.meta)}>否</span>
                )
              }
            />
            <KvRow
              label={t("flowForms.colGroup")}
              value={selectedField.groupName ?? t("flowForms.s3Ungrouped")}
            />
            {selectedField.dictKey != null && (
              <KvRow label={t("flowForms.s3Dict")} value={selectedField.dictKey} />
            )}
            {selectedField.semanticRole != null && (
              <KvRow label={t("flowForms.s3Semantic")} value={selectedField.semanticRole} />
            )}
            <div style={{ marginTop: 8 }} {...stylex.props(styles.sectionHint)}>
              {t("flowForms.s3EditInDesigner")}
            </div>
            <div style={{ marginTop: 8 }}>
              <Button size="sm" onClick={onOpenDesigner}>
                {t("flowForms.s3Refine")} →
              </Button>
            </div>
          </>
        )}
      </Panel>
    </>
  );

  return <StepScaffold left={left} center={center} right={right} />;
}
