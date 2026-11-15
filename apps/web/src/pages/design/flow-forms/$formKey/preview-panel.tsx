// 按节点预览侧板（R15 §11.5 壳先落——节点切换 START/用户任务/HISTORY + GET preview 消费；
// 后端 #14 R15-3/5 前为 501 占位 → 面板空态注记「随批解锁」；真实 PreviewView（可见块/
// 可编辑块/结构段/样例数据）数据面就绪后零改动接真。
import { ApiError } from "@kortex/api-client";
import { Empty, KeyCap, Panel, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { isNotImplementedError, useFlowFormPreview, type PreviewView } from "../api";
import type { NodeBindingLike } from "../session";

const styles = stylex.create({
  panel: {
    backgroundColor: "var(--kx-bg)",
    borderRadius: 10,
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 8,
    minHeight: 0,
  },
  head: { alignItems: "center", display: "flex", gap: 8 },
  headTitle: { fontSize: 13, fontWeight: 600 },
  spacer: { flex: 1 },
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
  scroll: {
    display: "flex",
    flex: "1 1 0%",
    flexDirection: "column",
    gap: 8,
    minHeight: 0,
    overflowY: "auto",
  },
});

type ViewSelection = { kind: "START" } | { kind: "TASK"; nodeKey: string } | { kind: "HISTORY" };

export function PreviewPanel({
  formKey,
  nodes,
  onClose,
}: {
  formKey: string;
  nodes: readonly NodeBindingLike[];
  onClose: () => void;
}) {
  const { t } = useTranslation();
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
    <div {...stylex.props(styles.panel)}>
      <div {...stylex.props(styles.head)}>
        <span {...stylex.props(styles.headTitle)}>{t("flowForms.pvTitle")}</span>
        <div {...stylex.props(styles.spacer)} />
        <button type="button" {...stylex.props(styles.link)} onClick={onClose}>
          {t("flowForms.pvClose")} ✕
        </button>
      </div>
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
