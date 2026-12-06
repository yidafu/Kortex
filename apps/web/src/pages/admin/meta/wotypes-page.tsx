import { useLocation, useNavigate } from "@tanstack/react-router";
import { Button, Input, ListRow, PageHeader, RowActions, Segmented, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import type { ReactNode } from "react";
import { errText, useWoTypeMutations, useWoTypeTree } from "./api";
import type { WoType } from "./api-types";
import { AdminCard, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 工单类型树列表页（/admin/wo-types——模板 A：PageHeader（新建类型 = 主操作，升独立页
// /admin/wo-types/new）+ 来源 Segmented + 树搜索 + E2E 过滤。行点击进 /admin/wo-types/$typeCode，
// 行内启停保留）。编码即路径；详情页签化（基本信息 / 表单绑定）。

type SourceFilter = "" | "BUILTIN" | "CUSTOM";

const styles = stylex.create({
  filterRow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  searchSlot: { display: "inline-flex", width: 240 },
  tree: { display: "flex", flexDirection: "column", gap: 2 },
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

/** 树搜索（命中 = 名称/编码/前缀包含；命中节点的祖先链保持可见防断链） */
function filterByKeyword(all: WoType[], keyword: string): WoType[] {
  const kw = keyword.trim().toLowerCase();
  if (kw === "") return all;
  const visible = new Set<string>();
  for (const node of all) {
    const hit =
      node.name.toLowerCase().includes(kw) ||
      node.typeCode.includes(kw) ||
      (node.prefix ?? "").toLowerCase().includes(kw);
    if (!hit) continue;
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
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const [sourceFilter, setSourceFilter] = useState<SourceFilter>("");
  const [keyword, setKeyword] = useState("");

  const treeQuery = useWoTypeTree();
  const nodes = useMemo(() => {
    const showE2e = showE2eFromUrl();
    void location.search;
    const base = (treeQuery.data ?? []).filter(
      (node) => showE2e || !isE2eName(node.name, node.typeCode),
    );
    return filterByKeyword(filterBySource(base, sourceFilter), keyword);
  }, [treeQuery.data, sourceFilter, keyword, location.search]);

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
      <ListRow
        key={node.typeCode}
        depth={depth}
        containsInteractive
        style={{ justifyContent: "space-between", minHeight: 30 }}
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
        <RowActions className={stylex.props(styles.nodeOps).className}>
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
        </RowActions>
      </ListRow>
    );
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.woTypes")}
        actions={
          <Button
            size="sm"
            variant="primary"
            onClick={() => void navigate({ to: "/admin/wo-types/new" })}
          >
            {t("adminMeta.wotypes.addType")}
          </Button>
        }
      />
      <div {...stylex.props(styles.filterRow)}>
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
        <span {...stylex.props(styles.searchSlot)}>
          <Input
            value={keyword}
            onChange={setKeyword}
            placeholder={t("admin.woTypes.searchPlaceholder")}
            ariaLabel={t("admin.woTypes.searchPlaceholder")}
            size="sm"
          />
        </span>
      </div>
      <div {...stylex.props(adminStyles.content)}>
        <AdminCard ariaLabel={t("adminMeta.wotypes.treeTitle")}>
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
        </AdminCard>
        <div {...stylex.props(adminStyles.note)}>{t("adminMeta.wotypes.codeRuleNote")}</div>
      </div>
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
