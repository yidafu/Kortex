// 按节点预览独立页（R15 §11.5 侧板拆页——整页 P1/L1 形态，路由 /design/flow-forms/$formKey/preview）。
// 节点切换 START/用户任务/HISTORY（复用侧板期 pv 键与交互形）+ GET /flow-forms/{formKey}/preview
// 消费（PreviewView：visibleBlocks/editableBlockKeys/sampleData）；错误/空态口径承 preview-panel 期。
import { ApiError } from "@kortex/api-client";
import { Empty, KeyCap, Panel, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { isNotImplementedError, useFlowForm, useFlowFormPreview, type PreviewView } from "../api";
import type { NodeBindingLike } from "../session";

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    height: "calc(100vh - 48px)",
    minWidth: 0,
    overflow: "hidden",
    padding: "16px 24px",
  },
  header: {
    alignItems: "center",
    display: "flex",
    flexShrink: 0,
    flexWrap: "wrap",
    gap: 10,
  },
  back: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    padding: 0,
    textDecoration: "underline",
  },
  title: { fontSize: 14, fontWeight: 600 },
  pageTitle: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  spacer: { flex: 1 },
  selectBar: { flexShrink: 0, maxWidth: 360 },
  scroll: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 8,
    minHeight: 0,
    overflowY: "auto",
  },
  chips: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  monoBox: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    maxHeight: 260,
    overflow: "auto",
    padding: 8,
    whiteSpace: "pre-wrap",
  },
});

type ViewSelection = { kind: "START" } | { kind: "TASK"; nodeKey: string } | { kind: "HISTORY" };

export function FlowFormNodePreviewPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { formKey } = useParams({ from: "/design/flow-forms/$formKey/preview" });
  const detail = useFlowForm(formKey);
  const nodes: NodeBindingLike[] = (detail.data?.nodeBindings ?? []).filter(
    (node) => node.nodeType === "userTask",
  );

  const [selection, setSelection] = useState<ViewSelection>({ kind: "START" });
  const viewMode =
    selection.kind === "START" ? "START" : selection.kind === "HISTORY" ? "HISTORY" : "TASK";
  const nodeKey = selection.kind === "TASK" ? selection.nodeKey : undefined;
  const preview = useFlowFormPreview(formKey, { nodeKey, viewMode }, true);
  const data: PreviewView | null = preview.data ?? null;

  const selectValue =
    selection.kind === "START"
      ? "__start"
      : selection.kind === "HISTORY"
        ? "__history"
        : selection.nodeKey;

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.header)}>
        <button
          type="button"
          {...stylex.props(styles.back)}
          onClick={() => void navigate({ to: "/design/flow-forms/$formKey", params: { formKey } })}
        >
          {t("flowForms.pvBackWorkbench")}
        </button>
        {detail.data != null && (
          <>
            <span {...stylex.props(styles.title)}>{detail.data.summary.name}</span>
            <KeyCap tone="violet">{formKey}</KeyCap>
            <Tag tone="muted">{detail.data.summary.status}</Tag>
          </>
        )}
        <div {...stylex.props(styles.spacer)} />
        <span {...stylex.props(styles.pageTitle)}>{t("flowForms.pvPageTitle")}</span>
      </div>
      <div {...stylex.props(styles.selectBar)}>
        <Select
          value={selectValue}
          onChange={(value) => {
            if (value === "__start") setSelection({ kind: "START" });
            else if (value === "__history") setSelection({ kind: "HISTORY" });
            else setSelection({ kind: "TASK", nodeKey: value });
          }}
          ariaLabel={t("flowForms.pvTitle")}
          size="sm"
          options={[
            { value: "__start", label: t("flowForms.pvViewStart") },
            ...nodes.map((node) => ({
              value: node.nodeKey,
              label: node.nodeName ?? node.nodeKey,
            })),
            { value: "__history", label: t("flowForms.pvViewHistory") },
          ]}
        />
      </div>
      <div {...stylex.props(styles.scroll)}>
        {preview.error !== null ? (
          isNotImplementedError(preview.error) ? (
            <Empty text={t("flowForms.pvEmpty")} />
          ) : (
            <Empty
              text={t("flowForms.pvLoadFailed", {
                message:
                  preview.error instanceof ApiError
                    ? `${preview.error.message}（${preview.error.code}）`
                    : String(preview.error),
              })}
            />
          )
        ) : data === null ? (
          <Empty text={t("flowForms.pvEmpty")} />
        ) : (
          <>
            <Panel title={t("flowForms.pvVisibleBlocks")}>
              <div {...stylex.props(styles.chips)}>
                {data.visibleBlocks.map((block) => (
                  <Tag key={block.blockKey} tone="violet">
                    {block.title}
                  </Tag>
                ))}
                {data.visibleBlocks.length === 0 && (
                  <span {...stylex.props(styles.muted)}>{t("flowForms.issueEmpty")}</span>
                )}
              </div>
            </Panel>
            <Panel title={t("flowForms.pvEditableBlocks")}>
              <div {...stylex.props(styles.chips)}>
                {data.editableBlockKeys.map((key) => (
                  <KeyCap key={key}>{key}</KeyCap>
                ))}
                {data.editableBlockKeys.length === 0 && (
                  <span {...stylex.props(styles.muted)}>{t("flowForms.issueEmpty")}</span>
                )}
              </div>
            </Panel>
            {data.sampleData !== null && data.sampleData !== undefined && (
              <Panel title={t("flowForms.pvSampleData")}>
                <div {...stylex.props(styles.monoBox)}>
                  {JSON.stringify(data.sampleData, null, 2)}
                </div>
              </Panel>
            )}
          </>
        )}
      </div>
    </div>
  );
}
