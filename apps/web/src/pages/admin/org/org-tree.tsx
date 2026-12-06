import * as stylex from "@stylexjs/stylex";
import { IconButton, ListRow } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { orgLayerSorted, useOrgLayer } from "./api";
import type { OrgType, OrgUnit } from "./api-types";

// 组织树（懒加载——GET /org-units/tree?parentId= 直亲层逐层取数，域 §2 运行规模假设：
// 1W 节点整树渲染不可行）。展开态 = 节点本地态（折叠卸载子层组件，取数随 queryKey 缓存）。

const styles = stylex.create({
  tree: {
    display: "flex",
    flexDirection: "column",
    gap: 2,
    overflowY: "auto",
  },
  row: {
    alignItems: "center",
    borderRadius: 6,
    display: "flex",
    gap: 4,
    minHeight: 28,
    paddingRight: 4,
  },
  rowSelected: {
    backgroundColor: "var(--kx-primary-soft)",
  },
  nameDisabled: {
    color: "var(--kx-fg-muted)",
  },
  typeTag: {
    color: "var(--kx-fg-muted)",
    flexShrink: 0,
    fontSize: 11,
  },
  emptyLayer: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "2px 0 2px 24px",
  },
  loading: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "2px 0 2px 24px",
  },
});

function orgTypeLabel(t: ReturnType<typeof useTranslation>["t"], orgType: OrgType): string {
  return t(`org.home.type${orgType}`);
}

function OrgTreeNode(props: {
  unit: OrgUnit;
  depth: number;
  selectedId: number | null;
  onSelect: (unit: OrgUnit) => void;
  match: (unit: OrgUnit) => boolean;
}) {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const disabled = props.unit.status === "DISABLED";
  return (
    <div>
      <div
        {...stylex.props(styles.row, props.selectedId === props.unit.id && styles.rowSelected)}
        style={{ paddingLeft: props.depth * 16 }}
      >
        <IconButton
          size="xs"
          aria-label={expanded ? `${props.unit.name} 折叠` : `${props.unit.name} 展开`}
          style={{ fontSize: 10 }}
          onClick={() => setExpanded((prev) => !prev)}
        >
          {expanded ? "▾" : "▸"}
        </IconButton>
        <ListRow
          className={stylex.props(disabled && styles.nameDisabled).className}
          style={{ width: "auto", padding: "2px 4px", fontSize: 12.5 }}
          onClick={() => props.onSelect(props.unit)}
        >
          {props.unit.name}
        </ListRow>
        <span {...stylex.props(styles.typeTag)}>{orgTypeLabel(t, props.unit.orgType)}</span>
        {disabled && <span {...stylex.props(styles.typeTag)}>{t("org.common.disabled")}</span>}
      </div>
      {expanded && (
        <OrgTreeLevel
          parentId={props.unit.id}
          depth={props.depth + 1}
          selectedId={props.selectedId}
          onSelect={props.onSelect}
          match={props.match}
        />
      )}
    </div>
  );
}

function OrgTreeLevel(props: {
  parentId: number;
  depth: number;
  selectedId: number | null;
  onSelect: (unit: OrgUnit) => void;
  match: (unit: OrgUnit) => boolean;
}) {
  const { t } = useTranslation();
  const layer = useOrgLayer(props.parentId);
  const children = orgLayerSorted(layer.data ?? []).filter((unit) => props.match(unit));
  if (layer.isPending) {
    return <div {...stylex.props(styles.loading)}>{t("org.common.loading")}</div>;
  }
  if (children.length === 0) {
    return null;
  }
  return (
    <div>
      {children.map((unit) => (
        <OrgTreeNode
          key={unit.id}
          unit={unit}
          depth={props.depth}
          selectedId={props.selectedId}
          onSelect={props.onSelect}
          match={props.match}
        />
      ))}
    </div>
  );
}

export function OrgTree(props: {
  selectedId: number | null;
  onSelect: (unit: OrgUnit) => void;
  /** 渲染期过滤（搜索关键词 + E2E 命名空间——懒加载树只滤已加载层，注释见页族头） */
  match?: (unit: OrgUnit) => boolean;
}) {
  const { t } = useTranslation();
  const rootLayer = useOrgLayer(null);
  const match = props.match ?? (() => true);
  const roots = orgLayerSorted(rootLayer.data ?? []).filter((unit) => match(unit));
  return (
    <div {...stylex.props(styles.tree)}>
      {rootLayer.isPending ? (
        <div {...stylex.props(styles.loading)}>{t("org.common.loading")}</div>
      ) : roots.length === 0 ? (
        <div {...stylex.props(styles.emptyLayer)}>{t("org.home.emptyTree")}</div>
      ) : (
        roots.map((unit) => (
          <OrgTreeNode
            key={unit.id}
            unit={unit}
            depth={0}
            selectedId={props.selectedId}
            onSelect={props.onSelect}
            match={match}
          />
        ))
      )}
    </div>
  );
}
