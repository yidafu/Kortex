// 步⑤ 节点 × 块（R15 §11.3⑤——行 = 块 × 列 = 用户任务矩阵，单元格三态「—/展示/编辑」点击循环；
// PUT node-bindings 全量替换 + 流程草稿 CAS 40980（期望值源 = detail.processDraftVersionNo）；
// 未绑块行头红标 / 零块节点列头红标（§11.3 校验提示）。
// 2026-12-02 布局收口：左=节点清单 + 隐式节点说明；中=覆盖度 + 矩阵；右=节点详情 / 本步达标。
import { ApiError } from "@kortex/api-client";
import {
  Button,
  Empty,
  KeyCap,
  ListRow,
  Panel,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type CSSProperties } from "react";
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
  readinessMap,
  unboundBlockKeys,
  type BindingMode,
  type NodeBindingLike,
} from "../../session";
import { KvRow, ReadinessCard, StepIntro } from "./step-chrome";
import { StepScaffold } from "./step-scaffold";

const styles = stylex.create({
  banner: {
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    padding: "6px 10px",
  },
  errorBanner: {
    borderColor: "var(--kx-danger)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    padding: "6px 10px",
  },
  coverage: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12,
    gap: 10,
    padding: "7px 10px",
  },
  coverageItem: { alignItems: "center", display: "flex", gap: 5 },
  legend: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 10 },
  legendItem: { alignItems: "center", display: "flex", fontSize: 12, gap: 5 },
  legendDot: {
    borderRadius: 3,
    display: "inline-block",
    height: 10,
    width: 10,
  },
  matrixWrap: { minWidth: 0, overflowX: "auto" },
  nodeThName: { color: "var(--kx-fg)", fontSize: 12.5, fontWeight: 600 },
  nodeThKey: { fontFamily: "var(--kx-font-mono)", fontSize: 10.5 },
  rowHead: { alignItems: "center", display: "flex", gap: 6, minWidth: 0 },
  blockName: { fontSize: 12.5, fontWeight: 500 },
  blockKey: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 10.5,
  },
  footer: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 10, paddingTop: 4 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
  nodeMain: { display: "flex", flexDirection: "column", gap: 1, minWidth: 0 },
  nodeName: { fontSize: 12.5, fontWeight: 500 },
  nodeKey: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  implicitRow: {
    alignItems: "center",
    borderBottom: "1px dashed var(--kx-border)",
    color: "var(--kx-fg-muted)",
    display: "flex",
    fontSize: 12,
    gap: 6,
    padding: "6px 4px",
  },
  emptyBox: { padding: "12px 0" },
});

/** 矩阵单元格三态外观（ListRow chip 缺省/选中两态之外补第三态——none 有描边、view 中性实底；
 * EDIT 态走 chip selected 色板 + 主色描边加粗） */
const CELL_STATE_STYLES: Record<"NONE" | "VIEW" | "EDIT", CSSProperties> = {
  NONE: {
    backgroundColor: "var(--kx-surface)",
    border: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
  },
  VIEW: {
    backgroundColor: "var(--kx-surface-2)",
    border: "1px solid var(--kx-border-2)",
    color: "var(--kx-fg)",
  },
  EDIT: {
    border: "1px solid var(--kx-primary)",
    fontWeight: 600,
  },
};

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
  const [selectedNodeKey, setSelectedNodeKey] = useState<string | null>(
    () => userTasks[0]?.nodeKey ?? null,
  );
  const versionNo = detail.processDraftVersionNo ?? 0;
  const step5 = readinessMap(detail.readiness)["5"];

  const unboundBlocks = unboundBlockKeys(blocks, matrix);
  const emptyNodes = emptyNodeKeys(
    userTasks.map((node) => node.nodeKey),
    matrix,
  );
  const coveredNodes = userTasks.length - emptyNodes.length;
  const activeNode = userTasks.find((node) => node.nodeKey === selectedNodeKey) ?? null;

  const cycleCell = (nodeKey: string, blockKey: string) => {
    setConflict(false);
    setSaveError(null);
    setSelectedNodeKey(nodeKey);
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

  const checks = [
    {
      label: t("flowForms.s5CheckNodes"),
      state: emptyNodes.length === 0 ? ("ok" as const) : ("bad" as const),
      hint: t("flowForms.s5CheckNodesHint", { covered: coveredNodes, total: userTasks.length }),
    },
    {
      label: t("flowForms.s5CheckBlocks"),
      state: unboundBlocks.length === 0 ? ("ok" as const) : ("warn" as const),
      hint: t("flowForms.s5CheckBlocksHint", { count: unboundBlocks.length }),
    },
    {
      label: t("flowForms.s5CheckEdit"),
      state: "ok" as const,
      hint: t("flowForms.s5CheckEditHint"),
    },
  ];

  const left = (
    <>
      <Panel
        title={t("flowForms.s5NodeList")}
        hint={t("flowForms.s5NodeCount", { count: userTasks.length })}
      >
        {userTasks.length === 0 ? (
          <div {...stylex.props(styles.muted)}>{t("flowForms.s5NoNodes")}</div>
        ) : (
          userTasks.map((node) => {
            const count = matrix.get(node.nodeKey)?.size ?? 0;
            return (
              <ListRow
                key={node.nodeKey}
                selected={selectedNodeKey === node.nodeKey}
                onClick={() => setSelectedNodeKey(node.nodeKey)}
              >
                <span {...stylex.props(styles.nodeMain)}>
                  <span {...stylex.props(styles.nodeName)}>{node.nodeName ?? node.nodeKey}</span>
                  <span {...stylex.props(styles.nodeKey)}>{node.nodeKey}</span>
                </span>
                <span {...stylex.props(styles.spacer)} />
                <Tag tone={count === 0 ? "danger" : "muted"}>
                  {count === 0
                    ? t("flowForms.s5UnboundBlock")
                    : `${count} ${t("flowForms.s3BlocksUnit")}`}
                </Tag>
              </ListRow>
            );
          })
        )}
      </Panel>
      <Panel title={t("flowForms.s5Implicit")} hint={t("flowForms.s5ImplicitHint")}>
        <div {...stylex.props(styles.implicitRow)}>
          <Tag tone="muted">START</Tag>
          <span>{t("flowForms.s5ImplicitStart")}</span>
          <span {...stylex.props(styles.spacer)} />
          <Tag tone="muted">{t("flowForms.s5ImplicitReadOnly")}</Tag>
        </div>
        <div {...stylex.props(styles.implicitRow)}>
          <Tag tone="muted">HISTORY</Tag>
          <span>{t("flowForms.s5ImplicitHistory")}</span>
          <span {...stylex.props(styles.spacer)} />
          <Tag tone="muted">{t("flowForms.s5ImplicitReadOnly")}</Tag>
        </div>
      </Panel>
    </>
  );

  const center = (
    <>
      <StepIntro
        step={5}
        title={t("flowForms.s5Title")}
        description={t("flowForms.s5Purpose")}
        actions={
          <Tag tone={emptyNodes.length === 0 ? "success" : "warning"} dot>
            {emptyNodes.length === 0
              ? t("flowForms.s5Covered")
              : t("flowForms.s5Uncovered", { count: emptyNodes.length })}
          </Tag>
        }
      />
      <Panel title={t("flowForms.s5Matrix")} hint={`${blocks.length} × ${userTasks.length}`} flush>
        <div style={{ padding: "10px 14px" }} {...stylex.props(styles.coverage)}>
          <span {...stylex.props(styles.coverageItem)}>
            <span
              {...stylex.props(styles.legendDot)}
              style={{ backgroundColor: "var(--kx-primary)" }}
            />
            {t("flowForms.s5CoverageNodes", { covered: coveredNodes, total: userTasks.length })}
          </span>
          <span {...stylex.props(styles.coverageItem)}>
            <span
              {...stylex.props(styles.legendDot)}
              style={{ backgroundColor: "var(--kx-violet)" }}
            />
            {t("flowForms.s5CoverageBlocks", {
              covered: blocks.length - unboundBlocks.length,
              total: blocks.length,
            })}
          </span>
          <span {...stylex.props(styles.spacer)} />
          <span {...stylex.props(styles.legend)}>
            <span {...stylex.props(styles.legendItem)}>
              <span
                {...stylex.props(styles.legendDot)}
                style={{ backgroundColor: "var(--kx-border-2)" }}
              />
              {t("flowForms.s5ModeNone")} / {t("flowForms.s5ModeView")}
            </span>
            <span {...stylex.props(styles.legendItem)}>
              <span
                {...stylex.props(styles.legendDot)}
                style={{ backgroundColor: "var(--kx-primary)" }}
              />
              {t("flowForms.s5ModeEdit")}
            </span>
          </span>
        </div>
        {userTasks.length === 0 || blocks.length === 0 ? (
          <div style={{ padding: 16 }}>
            <Empty
              text={userTasks.length === 0 ? t("flowForms.s5NoNodes") : t("flowForms.s5NoBlocks")}
            />
          </div>
        ) : (
          <div {...stylex.props(styles.matrixWrap)}>
            <Table ariaLabel={t("flowForms.s5Matrix")}>
              <THead>
                <Tr>
                  <Th style={{ position: "sticky", top: 0, zIndex: 1 }}>
                    {t("flowForms.s3Title")}
                  </Th>
                  {userTasks.map((node) => {
                    const noBlocks = emptyNodes.includes(node.nodeKey);
                    return (
                      <Th
                        key={node.nodeKey}
                        style={{
                          minWidth: 150,
                          position: "sticky",
                          textAlign: "center",
                          top: 0,
                          zIndex: 1,
                        }}
                      >
                        <ListRow
                          onClick={() => setSelectedNodeKey(node.nodeKey)}
                          style={{
                            display: "inline-flex",
                            flexDirection: "column",
                            gap: 2,
                            padding: 0,
                            textAlign: "center",
                            width: "auto",
                          }}
                        >
                          <span {...stylex.props(styles.nodeThName)}>
                            {node.nodeName ?? node.nodeKey}
                          </span>
                          <span {...stylex.props(styles.nodeThKey)}>{node.nodeKey}</span>
                          {noBlocks && <Tag tone="danger">{t("flowForms.s5UnboundBlock")}</Tag>}
                        </ListRow>
                      </Th>
                    );
                  })}
                </Tr>
              </THead>
              <TBody>
                {blocks.map((block) => {
                  const blockUnbound = unboundBlocks.includes(block.blockKey);
                  return (
                    <Tr key={block.blockKey}>
                      <Td>
                        <div {...stylex.props(styles.rowHead)}>
                          <span>
                            <span {...stylex.props(styles.blockName)}>{block.title}</span>
                            <span style={{ marginLeft: 6 }} {...stylex.props(styles.blockKey)}>
                              {block.blockKey}
                            </span>
                          </span>
                          {blockUnbound && (
                            <Tag tone="warning">{t("flowForms.s5UnboundBlock")}</Tag>
                          )}
                        </div>
                      </Td>
                      {userTasks.map((node) => {
                        const mode = matrix.get(node.nodeKey)?.get(block.blockKey) ?? null;
                        return (
                          <Td key={node.nodeKey} style={{ textAlign: "center" }}>
                            <ListRow
                              variant="chip"
                              selected={mode === "EDIT"}
                              aria-label={t("flowForms.s5CellAria", {
                                block: block.title,
                                node: node.nodeName ?? node.nodeKey,
                              })}
                              style={{
                                justifyContent: "center",
                                minWidth: 62,
                                ...(mode === null
                                  ? CELL_STATE_STYLES.NONE
                                  : CELL_STATE_STYLES[mode]),
                              }}
                              onClick={() => {
                                cycleCell(node.nodeKey, block.blockKey);
                              }}
                            >
                              {mode === null
                                ? t("flowForms.s5ModeNone")
                                : mode === "VIEW"
                                  ? t("flowForms.s5ModeView")
                                  : t("flowForms.s5ModeEdit")}
                            </ListRow>
                          </Td>
                        );
                      })}
                    </Tr>
                  );
                })}
              </TBody>
            </Table>
          </div>
        )}
      </Panel>
      <Panel title={t("flowForms.s5SemanticsTitle")} hint={t("flowForms.s5SemanticsHint")}>
        <KvRow
          label={t("flowForms.s5SemInput")}
          value={
            <span style={{ fontFamily: "var(--kx-font-mono)" }}>
              taskRef(releaseId, nodeKey, viewMode)
            </span>
          }
        />
        <KvRow
          label={t("flowForms.s5SemBinding")}
          value={
            <span style={{ fontFamily: "var(--kx-font-mono)" }}>release.nodeBindings[nodeKey]</span>
          }
        />
        <KvRow label={t("flowForms.s5SemView")} value={t("flowForms.s5SemViewValue")} />
        <KvRow label={t("flowForms.s5SemRender")} value={t("flowForms.s5SemRenderValue")} />
        <div {...stylex.props(styles.muted)} style={{ marginTop: 4 }}>
          {t("flowForms.s5SemNote")}
        </div>
      </Panel>
    </>
  );

  const right = (
    <>
      <ReadinessCard ready={step5.ready} reason={step5.reason} checks={checks} />
      <Panel
        title={t("flowForms.s5NodeDetail")}
        actions={activeNode !== null ? <Tag tone="primary">userTask</Tag> : undefined}
      >
        {activeNode === null ? (
          <div {...stylex.props(styles.muted)}>{t("flowForms.s5SelectNode")}</div>
        ) : (
          <>
            <KvRow label={t("flowForms.colLabel")} value={activeNode.nodeName ?? "—"} />
            <KvRow label="nodeKey" value={<KeyCap tone="muted">{activeNode.nodeKey}</KeyCap>} />
            <KvRow
              label={t("flowForms.s5BoundBlocks")}
              value={`${matrix.get(activeNode.nodeKey)?.size ?? 0} / ${blocks.length}`}
            />
            {[...(matrix.get(activeNode.nodeKey)?.entries() ?? [])].map(([blockKey, mode]) => (
              <KvRow
                key={blockKey}
                label={blocks.find((block) => block.blockKey === blockKey)?.title ?? blockKey}
                value={
                  <Tag tone={mode === "EDIT" ? "primary" : "muted"}>
                    {mode === "EDIT" ? t("flowForms.s5ModeEdit") : t("flowForms.s5ModeView")}
                  </Tag>
                }
              />
            ))}
            {(matrix.get(activeNode.nodeKey)?.size ?? 0) === 0 && (
              <div {...stylex.props(styles.muted)}>{t("flowForms.s5NodeEmpty")}</div>
            )}
          </>
        )}
      </Panel>
    </>
  );

  return (
    <StepScaffold
      banner={
        <>
          {conflict && <div {...stylex.props(styles.errorBanner)}>{t("flowForms.s5Conflict")}</div>}
          {saveError !== null && <div {...stylex.props(styles.errorBanner)}>{saveError}</div>}
        </>
      }
      left={left}
      center={center}
      centerFooter={
        <div {...stylex.props(styles.footer)}>
          <span {...stylex.props(styles.muted)}>{t("flowForms.s5CycleHint")}</span>
          <div {...stylex.props(styles.spacer)} />
          <Button
            variant="primary"
            disabled={userTasks.length === 0 || save.isPending}
            onClick={doSave}
          >
            {t("flowForms.s5Save")}
          </Button>
        </div>
      }
      right={right}
    />
  );
}
