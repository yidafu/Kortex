// 类型树导航（R14-b：会话从类型树进入——L2a 左栏 240；树位 + 启用态；一期全量树 scope=full）。
import { useTranslation } from "react-i18next";
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  wrap: { display: "flex", flexDirection: "column", minWidth: 0, height: "100%" },
  scroll: { flex: "1 1 0%", overflowY: "auto", minHeight: 0, paddingBottom: 12 },
  node: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 6,
    minHeight: 28,
    paddingInline: 8,
    textAlign: "left",
    width: "100%",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  active: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    fontWeight: 500,
    ":hover": { backgroundColor: "var(--kx-primary-soft)" },
  },
  disabledType: {
    color: "var(--kx-fg-muted)",
    opacity: 0.7,
  },
  caret: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontSize: 12,
    padding: 0,
    width: 14,
  },
  leafDot: {
    flexShrink: 0,
  },
  name: { overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12.5, padding: 12 },
});

export interface TypeTreeNavProps {
  tree: readonly {
    typeCode: string;
    name: string;
    level: number;
    prefix?: string | null;
    status: string;
    children?: readonly unknown[] | null;
  }[];
  activeTypeCode: string | null;
  onSelect: (typeCode: string) => void;
}

/** 可展开类型树（默认展开全部分支——30+ 类型量级一屏可达；叶子点击进入会话） */
export function TypeTreeNav({ tree, activeTypeCode, onSelect }: TypeTreeNavProps) {
  const { t } = useTranslation();
  return (
    <div {...stylex.props(styles.wrap)}>
      <div role="tree" aria-label={t("modeling.title")} {...stylex.props(styles.scroll)}>
        {tree.length === 0 && <div {...stylex.props(styles.empty)}>{t("forms.emptyHint")}</div>}
        {tree.map((node) => (
          <TreeBranch
            key={node.typeCode}
            node={node}
            depth={0}
            activeTypeCode={activeTypeCode}
            onSelect={onSelect}
          />
        ))}
      </div>
    </div>
  );
}

type TreeLike = TypeTreeNavProps["tree"][number];

function TreeBranch({
  node,
  depth,
  activeTypeCode,
  onSelect,
}: {
  node: TreeLike;
  depth: number;
  activeTypeCode: string | null;
  onSelect: (typeCode: string) => void;
}) {
  const children = (node.children ?? []) as readonly TreeLike[];
  const hasChildren = children.length > 0;
  const enabled = node.status === "ENABLED";
  return (
    <>
      <div
        role="treeitem"
        aria-selected={node.typeCode === activeTypeCode}
        aria-expanded={hasChildren ? true : undefined}
      >
        <button
          type="button"
          onClick={() => {
            onSelect(node.typeCode);
          }}
          {...stylex.props(
            styles.node,
            node.typeCode === activeTypeCode && styles.active,
            !enabled && styles.disabledType,
          )}
          style={{ paddingInlineStart: 8 + depth * 14 }}
          title={node.typeCode}
        >
          <span aria-hidden="true" {...stylex.props(styles.leafDot)}>
            {hasChildren ? "▸" : "·"}
          </span>
          <span {...stylex.props(styles.name)}>{node.name}</span>
        </button>
      </div>
      {hasChildren &&
        children.map((child) => (
          <TreeBranch
            key={child.typeCode}
            node={child}
            depth={depth + 1}
            activeTypeCode={activeTypeCode}
            onSelect={onSelect}
          />
        ))}
    </>
  );
}
