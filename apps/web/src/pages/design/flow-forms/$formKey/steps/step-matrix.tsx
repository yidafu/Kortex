// 步⑤ 节点 × 块（R15 §11.3⑤——行 = 块 × 列 = 用户任务矩阵，单元格三态「—/展示/编辑」点击循环；
// PUT node-bindings 全量替换 + 流程草稿 CAS 40980（期望值源 = detail.processDraftVersionNo）；
// 未绑块行头红标 / 零块节点列头红标（§11.3 校验提示）。
import { ApiError } from "@kortex/api-client";
import { Button, Empty, KeyCap, Panel, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  isConflictError,
  isNotImplementedError,
  useNodeBindingsMutation,
  type FlowFormDetail,
} from "../../api";
import {
  bindingsToMatrix,
  emptyNodeKeys,
  matrixToBindings,
  nextBindingMode,
  unboundBlockKeys,
  type BindingMode,
  type NodeBindingLike,
} from "../../session";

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
  errorBanner: {
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
  table: { borderCollapse: "collapse", fontSize: 12.5, width: "100%" },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontWeight: 400,
    padding: "6px 10px",
    textAlign: "left",
    whiteSpace: "nowrap",
  },
  td: { borderBottom: "1px solid var(--kx-border)", padding: "4px 10px" },
  cell: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    minWidth: 64,
    padding: "4px 10px",
  },
  cellView: { borderColor: "var(--kx-primary)", color: "var(--kx-primary)" },
  cellEdit: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "var(--kx-primary)",
    color: "var(--kx-primary)",
    fontWeight: 600,
  },
  footer: { alignItems: "center", display: "flex", gap: 10, marginTop: 12 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
  rowHead: { alignItems: "center", display: "flex", gap: 6 },
});

export function StepMatrix({ formKey, detail }: { formKey: string; detail: FlowFormDetail }) {
  const { t } = useTranslation();
  const { save } = useNodeBindingsMutation(formKey);
  const userTasks: NodeBindingLike[] = detail.nodeBindings.filter(
    (node) => node.nodeType === "userTask",
  );
  const blocks = [...detail.blocks].sort((a, b) => a.sortNo - b.sortNo);
  const [matrix, setMatrix] = useState(() => bindingsToMatrix(detail.nodeBindings));
  const [conflict, setConflict] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const versionNo = detail.processDraftVersionNo ?? 0;

  const unboundBlocks = unboundBlockKeys(blocks, matrix);
  const emptyNodes = emptyNodeKeys(
    userTasks.map((node) => node.nodeKey),
    matrix,
  );

  const cycleCell = (nodeKey: string, blockKey: string) => {
    setConflict(false);
    setSaveError(null);
    setMatrix((prev) => {
      const cells = new Map(prev.get(nodeKey) ?? new Map<string, BindingMode>());
      const nextMode = nextBindingMode(cells.get(blockKey) ?? null);
      if (nextMode === null) cells.delete(blockKey);
      else cells.set(blockKey, nextMode);
      const next = new Map(prev);
      next.set(nodeKey, cells);
      return next;
    });
  };

  const doSave = () => {
    setConflict(false);
    setSaveError(null);
    const nodeNameOf = (nodeKey: string) =>
      userTasks.find((node) => node.nodeKey === nodeKey)?.nodeName ?? null;
    save.mutate(
      {
        bindings: matrixToBindings(
          matrix,
          userTasks.map((node) => node.nodeKey),
          nodeNameOf,
        ),
        versionNo,
      },
      {
        onSuccess: (view) => {
          setMatrix(bindingsToMatrix(view));
          toast(t("flowForms.s5Saved"), "success");
        },
        onError: (err) => {
          if (isConflictError(err)) setConflict(true);
          else if (isNotImplementedError(err)) setSaveError(t("flowForms.notImplementedBanner"));
          else
            setSaveError(
              t("flowForms.s5SaveFailed", {
                message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
              }),
            );
        },
      },
    );
  };

  return (
    <div>
      {conflict && <div {...stylex.props(styles.errorBanner)}>{t("flowForms.s5Conflict")}</div>}
      {saveError !== null && <div {...stylex.props(styles.errorBanner)}>{saveError}</div>}
      <Panel title={t("flowForms.s5Matrix")} hint={`${blocks.length} × ${userTasks.length}`}>
        {userTasks.length === 0 || blocks.length === 0 ? (
          <Empty
            text={userTasks.length === 0 ? t("flowForms.s5NoNodes") : t("flowForms.s5NoBlocks")}
          />
        ) : (
          <table {...stylex.props(styles.table)}>
            <thead>
              <tr>
                <th {...stylex.props(styles.th)}>{t("flowForms.s3Title")}</th>
                {userTasks.map((node) => (
                  <th key={node.nodeKey} {...stylex.props(styles.th)}>
                    <span {...stylex.props(styles.rowHead)}>
                      {node.nodeName ?? node.nodeKey}
                      {emptyNodes.includes(node.nodeKey) && (
                        <Tag tone="danger" dot>
                          {t("flowForms.s5UnboundBlock")}
                        </Tag>
                      )}
                    </span>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {blocks.map((block) => {
                const blockUnbound = unboundBlocks.includes(block.blockKey);
                return (
                  <tr key={block.blockKey}>
                    <td {...stylex.props(styles.td)}>
                      <span {...stylex.props(styles.rowHead)}>
                        {block.title}
                        <KeyCap tone="muted">{block.blockKey}</KeyCap>
                        {blockUnbound && (
                          <Tag tone="danger" dot>
                            {t("flowForms.s5UnboundBlock")}
                          </Tag>
                        )}
                      </span>
                    </td>
                    {userTasks.map((node) => {
                      const mode = matrix.get(node.nodeKey)?.get(block.blockKey) ?? null;
                      return (
                        <td key={node.nodeKey} {...stylex.props(styles.td)}>
                          <button
                            type="button"
                            aria-label={t("flowForms.s5CellAria", {
                              block: block.title,
                              node: node.nodeName ?? node.nodeKey,
                            })}
                            {...stylex.props(
                              styles.cell,
                              mode === "VIEW" && styles.cellView,
                              mode === "EDIT" && styles.cellEdit,
                            )}
                            onClick={() => {
                              cycleCell(node.nodeKey, block.blockKey);
                            }}
                          >
                            {mode === null
                              ? t("flowForms.s5ModeNone")
                              : mode === "VIEW"
                                ? t("flowForms.s5ModeView")
                                : t("flowForms.s5ModeEdit")}
                          </button>
                        </td>
                      );
                    })}
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
        <div {...stylex.props(styles.footer)}>
          <span {...stylex.props(styles.muted)}>
            {t("flowForms.s5ModeNone")} → {t("flowForms.s5ModeView")} → {t("flowForms.s5ModeEdit")}{" "}
            → {t("flowForms.s5ModeNone")}
          </span>
          <div {...stylex.props(styles.spacer)} />
          <Button
            variant="primary"
            disabled={userTasks.length === 0 || save.isPending}
            onClick={doSave}
          >
            {t("flowForms.s5Save")}
          </Button>
        </div>
      </Panel>
    </div>
  );
}
