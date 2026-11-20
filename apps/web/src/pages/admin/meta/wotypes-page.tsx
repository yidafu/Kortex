import { useNavigate } from "@tanstack/react-router";
import { Button, Panel, Segmented, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import type { ReactNode } from "react";
import { errText, useWoTypeMutations, useWoTypeTree } from "./api";
import type { WoType } from "./api-types";
import { WoTypeCreateDialog } from "./wotype-create-dialog";

// 工单类型树列表页（/admin/wo-types——原 WoTypesPane 左侧树面升格为页主体）：
// source 筛选 + 三级树（编码即路径；行点击进 /admin/wo-types/$typeCode 详情，
// 行内启停保留）；类型详情（改名/排序 CAS + 归属表单只读）迁详情页。

type SourceFilter = "" | "BUILTIN" | "CUSTOM";

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  crumbbar: {
    alignItems: "center",
    display: "flex",
    gap: 10,
    padding: "8px 24px 0",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "16px 24px 8px",
  },
  p1: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 980,
    margin: "0 auto",
    width: "100%",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 10,
  },
  filter: { marginBottom: 10 },
  tree: { display: "flex", flexDirection: "column", gap: 2 },
  node: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 8,
    justifyContent: "space-between",
    minHeight: 30,
    padding: "3px 8px",
    width: "100%",
    textAlign: "left",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  nodeLabel: { alignItems: "baseline", display: "flex", gap: 8, minWidth: 0 },
  nodeName: { fontWeight: 500, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "pre" },
  nodeCode: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    whiteSpace: "pre",
  },
  nodeDisabled: { opacity: 0.55 },
  nodeOps: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4 },
  disabledHint: { color: "var(--kx-fg-muted)", fontSize: 12 },
  note: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.55,
    marginTop: 10,
  },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

/** 来源筛选（D34 内置资产可视化）：命中面 = source 匹配节点 ∪ 其祖先链（AABBCC 定长码两级回退，
 *  父码缺位会使树断链——原仓 filterBySource 同构迁移） */
function filterBySource(all: WoType[], source: SourceFilter): WoType[] {
  if (source === "") return all;
  const visible = new Set<string>();
  for (const node of all) {
    if ((node.source ?? "CUSTOM") !== source) continue;
    let cursor = node.typeCode;
    while (cursor.length === 6 && !visible.has(cursor)) {
      visible.add(cursor);
      const parent = cursor.endsWith("00")
        ? cursor.slice(0, 2) + "0000"
        : cursor.slice(0, 4) + "00";
      if (parent === cursor) break;
      cursor = parent;
    }
  }
  return all.filter((node) => visible.has(node.typeCode));
}

export function WoTypesTreePage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [createOpen, setCreateOpen] = useState(false);
  const [sourceFilter, setSourceFilter] = useState<SourceFilter>("");

  const treeQuery = useWoTypeTree();
  const nodes = useMemo(
    () => filterBySource(treeQuery.data ?? [], sourceFilter),
    [treeQuery.data, sourceFilter],
  );

  const { changeStatus } = useWoTypeMutations();

  async function toggleStatus(type: WoType): Promise<void> {
    const nextStatus = type.status === "ENABLED" ? "DISABLED" : "ENABLED";
    try {
      await changeStatus.mutateAsync({
        typeCode: type.typeCode,
        body: { status: nextStatus, version: type.versionNo },
      });
      toast(
        nextStatus === "ENABLED"
          ? t("adminMeta.wotypes.typeEnabled")
          : t("adminMeta.wotypes.typeDisabled"),
        "success",
      );
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  function renderNode(node: WoType, depth: number): ReactNode {
    const disabled = node.status === "DISABLED";
    return (
      <button
        key={node.typeCode}
        type="button"
        {...stylex.props(styles.node)}
        style={{ paddingLeft: 8 + depth * 20 }}
        onClick={() =>
          void navigate({ to: "/admin/wo-types/$typeCode", params: { typeCode: node.typeCode } })
        }
      >
        <span {...stylex.props(styles.nodeLabel, disabled && styles.nodeDisabled)}>
          <span {...stylex.props(styles.nodeName)}>{node.name}</span>
          {(node.source ?? "CUSTOM") === "BUILTIN" && (
            <Tag tone="violet">{t("adminMeta.wotypes.sourceBuiltin")}</Tag>
          )}
          <span {...stylex.props(styles.nodeCode)}>
            {node.typeCode}
            {node.prefix !== null && node.prefix !== undefined ? ` · ${node.prefix}` : ""}
          </span>
        </span>
        <span {...stylex.props(styles.nodeOps)} onClick={(e) => e.stopPropagation()}>
          {disabled && (
            <span {...stylex.props(styles.disabledHint)}>
              {t("adminMeta.wotypes.disabledHint")}
            </span>
          )}
          <Button
            size="sm"
            variant="ghost"
            disabled={changeStatus.isPending}
            onClick={() => void toggleStatus(node)}
          >
            {t(disabled ? "adminMeta.common.enable" : "adminMeta.common.disable")}
          </Button>
          <Tag tone={disabled ? "muted" : "success"} dot>
            {t(disabled ? "adminMeta.common.disabled" : "adminMeta.common.enabled")}
          </Tag>
        </span>
      </button>
    );
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("nav.admin.woTypes")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.p1)}>
          <Panel
            title={t("adminMeta.wotypes.treeTitle")}
            hint={t("adminMeta.wotypes.codeImmutable")}
            actions={
              <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
                {t("adminMeta.wotypes.addType")}
              </Button>
            }
          >
            <div {...stylex.props(styles.filter)}>
              <Segmented
                value={sourceFilter}
                onChange={(next) => setSourceFilter(next as SourceFilter)}
                size="sm"
                ariaLabel={t("adminMeta.wotypes.sourceFilter")}
                options={[
                  { value: "", label: t("adminMeta.wotypes.sourceAll") },
                  { value: "BUILTIN", label: t("adminMeta.wotypes.sourceBuiltin") },
                  { value: "CUSTOM", label: t("adminMeta.wotypes.sourceCustom") },
                ]}
              />
            </div>
            {treeQuery.isLoading ? (
              <span {...stylex.props(styles.empty)}>{t("adminMeta.common.loading")}</span>
            ) : (
              <div {...stylex.props(styles.tree)}>
                {renderTree(nodes, 0, "", renderNode)}
                {nodes.length === 0 && (
                  <span {...stylex.props(styles.empty)}>{t("adminMeta.wotypes.emptyTree")}</span>
                )}
              </div>
            )}
            <div {...stylex.props(styles.note)}>{t("adminMeta.wotypes.codeRuleNote")}</div>
          </Panel>
        </div>
      </div>
      {createOpen && <WoTypeCreateDialog onClose={() => setCreateOpen(false)} />}
    </div>
  );
}

/** TREE 递归组装（parentCode 前端组树 + 同级 sortNo→code 排序） */
function renderTree(
  nodes: WoType[],
  depth: number,
  parentCode: string,
  render: (node: WoType, depth: number) => ReactNode,
): ReactNode[] {
  const children = nodes
    .filter((node) => node.parentCode === parentCode)
    .sort((a, b) => a.sortNo - b.sortNo || a.typeCode.localeCompare(b.typeCode));
  const out: ReactNode[] = [];
  for (const child of children) {
    out.push(render(child, depth));
    out.push(...renderTree(nodes, depth + 1, child.typeCode, render));
  }
  return out;
}
