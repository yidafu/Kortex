// 业务建模入口页（P1 + L2a 左树——路由布局方案 §6.2：页头 + 类型树搜索 + E2E 命名空间默认隐藏；
// R14：入口 = 类型树导航，会话本体在 /design/modeling/$typeCode（type-session 壳 + 页签子路由））。
// 树筛选本地态（modeling 入口路由未注册 validateSearch——URL 槽位缺位，本地过滤即可）。
import { useNavigate } from "@tanstack/react-router";
import { Empty, Input, LinkButton, PageHeader, Panel } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { isE2eName } from "../../../lib/fmt";
import { useWoTypeTree, type WoTypeNode } from "./api";
import { TypeTreeNav } from "./components/type-tree-nav";
import { ensureDesignStrings } from "../strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minHeight: 0 },
  layout: {
    alignItems: "stretch",
    display: "flex",
    gap: 16,
    minHeight: 320,
    minWidth: 0,
  },
  treePanel: { flex: "0 0 240px", minWidth: 0 },
  treeSearch: { marginBottom: 8 },
  mainCol: { display: "flex", flex: "1 1 0%", flexDirection: "column", minWidth: 0 },
  emptyMain: { alignItems: "center", display: "flex", flex: "1 1 0%", flexDirection: "column" },
  links: { alignItems: "center", display: "flex", gap: 16, marginTop: 12 },
});

/** 树过滤：E2E 命名空间整枝剪除（递归——任意层级的 e2e-* 节点均隐藏）+ 名称/编码命中保留子树
 * （同时保留命中节点的祖先链，保层级可读） */
function filterTree(nodes: readonly WoTypeNode[], keyword: string, showE2E: boolean): WoTypeNode[] {
  const text = keyword.trim().toLowerCase();
  const keep = (node: WoTypeNode): WoTypeNode | null => {
    if (!showE2E && isE2eName(node.typeCode, node.name)) return null;
    const keptChildren = (node.children ?? [])
      .map(keep)
      .filter((child): child is WoTypeNode => child !== null);
    if (text === "") return { ...node, children: keptChildren };
    const selfHit =
      node.name.toLowerCase().includes(text) || node.typeCode.toLowerCase().includes(text);
    if (selfHit || keptChildren.length > 0) {
      return { ...node, children: keptChildren };
    }
    return null;
  };
  return nodes.map(keep).filter((node): node is WoTypeNode => node !== null);
}

export function ModelingWorkbenchPage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const tree = useWoTypeTree();
  const showE2E =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("showE2E") === "1";
  const [keyword, setKeyword] = useState("");

  const visibleTree = useMemo(
    () => filterTree(tree.data ?? [], keyword, showE2E),
    [tree.data, keyword, showE2E],
  );

  const openSession = (typeCode: string): void => {
    void navigate({ to: "/design/modeling/$typeCode", params: { typeCode } });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader title={t("modeling.title")} desc={t("design.modeling.entryDesc")} />
      <div {...stylex.props(styles.layout)}>
        <div {...stylex.props(styles.treePanel)}>
          <Panel title={t("modeling.crumb")} flush>
            <div style={{ padding: 12 }}>
              <div {...stylex.props(styles.treeSearch)}>
                <Input
                  value={keyword}
                  onChange={setKeyword}
                  ariaLabel={t("design.modeling.searchType")}
                  placeholder={t("design.modeling.searchType")}
                />
              </div>
              <TypeTreeNav tree={visibleTree} activeTypeCode={null} onSelect={openSession} />
            </div>
          </Panel>
        </div>
        <div {...stylex.props(styles.mainCol)}>
          <div {...stylex.props(styles.emptyMain)}>
            <Empty text={t("modeling.pickType")} />
            <div {...stylex.props(styles.links)}>
              <LinkButton underline onClick={() => void navigate({ to: "/design/tables" })}>
                {t("design.modeling.releaseOpenTables")} →
              </LinkButton>
              <LinkButton underline onClick={() => void navigate({ to: "/design/forms" })}>
                {t("design.modeling.releaseOpenDesigner")} →
              </LinkButton>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
