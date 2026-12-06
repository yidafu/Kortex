import { useParams } from "@tanstack/react-router";
import { Button, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useDictItemMutations, useDictItems, useDictTypes } from "./api";
import type { DictItem, DictType } from "./api-types";
import { deepestLeaf, fullPathLabel } from "./dict-shared";
import { DictDetailScaffold } from "./dict-scaffold";
import { DictItemEditDialog } from "./dict-item-edit-dialog";
import { DictMoveDialog } from "./dict-move-dialog";
import { AdminCard } from "../kit";

// 字典详情·字典项页签（/admin/dicts/$dictKey/items——原详情页项维护工作区整体迁入：
// 项行树（TREE 递归 / FLAT 平铺 + ＋子项 / 编辑 / 子树移动 / 启停）+ 级联样例）。

const styles = stylex.create({
  lines: { display: "flex", flexDirection: "column", gap: 2 },
  line: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    display: "flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 8,
    justifyContent: "space-between",
    minHeight: 30,
    padding: "3px 8px",
    width: "100%",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
  },
  lineLabel: { alignItems: "baseline", display: "flex", gap: 8, minWidth: 0 },
  lineName: { overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "pre" },
  lineCode: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
  },
  lineDisabled: { opacity: 0.55 },
  disabledSuffix: { color: "var(--kx-fg-muted)", fontSize: 12 },
  lineOps: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4 },
  cascade: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 12,
    padding: "8px 10px",
  },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

type ItemEditing = { editing: DictItem | null; parentCode: string } | null;

export function DictItemsTab() {
  const params = useParams({ strict: false }) as { dictKey?: string };
  const dictKey = params.dictKey ?? "";
  const { t } = useTranslation();
  const [itemEditing, setItemEditing] = useState<ItemEditing>(null);
  const [moving, setMoving] = useState<DictItem | null>(null);

  const typesQuery = useDictTypes();
  const current: DictType | null =
    (typesQuery.data ?? []).find((type) => type.dictKey === dictKey) ?? null;

  const itemsQuery = useDictItems(current?.dictKey ?? null);
  const items = itemsQuery.data ?? [];

  const { update: updateItem } = useDictItemMutations();

  async function toggleItemStatus(item: DictItem): Promise<void> {
    try {
      await updateItem.mutateAsync({
        dictKey: item.dictKey,
        itemCode: item.itemCode,
        body: {
          status: item.status === "ENABLED" ? "DISABLED" : "ENABLED",
          version: item.versionNo,
        },
      });
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  function renderLine(item: DictItem, depth: number): ReactNode {
    const disabled = item.status === "DISABLED";
    const isTree = current?.structure === "TREE";
    return (
      <div
        key={item.itemCode}
        {...stylex.props(styles.line)}
        style={{ paddingLeft: 8 + depth * 20 }}
      >
        <span {...stylex.props(styles.lineLabel, disabled && styles.lineDisabled)}>
          <span {...stylex.props(styles.lineName)}>{item.label}</span>
          <span {...stylex.props(styles.lineCode)}>{item.itemCode}</span>
          {disabled && (
            <span {...stylex.props(styles.disabledSuffix)}>
              {t("adminMeta.dicts.disabledSuffix")}
            </span>
          )}
        </span>
        <span {...stylex.props(styles.lineOps)}>
          {isTree && !disabled && (
            <Button
              size="sm"
              variant="ghost"
              onClick={() => setItemEditing({ editing: null, parentCode: item.itemCode })}
            >
              {t("adminMeta.dicts.addChild")}
            </Button>
          )}
          <Button
            size="sm"
            variant="ghost"
            onClick={() => setItemEditing({ editing: item, parentCode: item.parentCode })}
          >
            {t("adminMeta.common.edit")}
          </Button>
          {isTree && (
            <Button size="sm" variant="ghost" onClick={() => setMoving(item)}>
              {t("adminMeta.dicts.moveLabel")}
            </Button>
          )}
          <Button
            size="sm"
            variant="ghost"
            disabled={updateItem.isPending}
            onClick={() => void toggleItemStatus(item)}
          >
            {t(disabled ? "adminMeta.common.enable" : "adminMeta.common.disable")}
          </Button>
        </span>
      </div>
    );
  }

  return (
    <DictDetailScaffold
      dictKey={dictKey}
      activeKey="items"
      actions={
        <Button
          size="sm"
          variant="primary"
          disabled={current === null}
          onClick={() => setItemEditing({ editing: null, parentCode: "" })}
        >
          {t("adminMeta.dicts.addItem")}
        </Button>
      }
    >
      {current !== null && (
        <AdminCard ariaLabel={t("page.admin.dictItems")}>
          {items.length === 0 ? (
            <span {...stylex.props(styles.empty)}>{t("adminMeta.dicts.noItems")}</span>
          ) : (
            <div {...stylex.props(styles.lines)}>
              {current.structure === "TREE"
                ? renderTreeLines(items, 0, "", renderLine)
                : [...items]
                    .sort((a, b) => a.sortNo - b.sortNo || a.itemCode.localeCompare(b.itemCode))
                    .map((item) => renderLine(item, 0))}
            </div>
          )}
          {current.structure === "TREE" && items.length > 0 && (
            <div {...stylex.props(styles.cascade)}>
              {t("adminMeta.dicts.cascadeSample")}
              {fullPathLabel(items, deepestLeaf(items))}
            </div>
          )}
        </AdminCard>
      )}
      {current !== null && itemEditing !== null && (
        <DictItemEditDialog
          dictType={current}
          items={items}
          editing={itemEditing.editing}
          defaultParentCode={itemEditing.parentCode}
          onClose={() => setItemEditing(null)}
        />
      )}
      {current !== null && moving !== null && (
        <DictMoveDialog
          dictType={current}
          items={items}
          item={moving}
          onClose={() => setMoving(null)}
        />
      )}
    </DictDetailScaffold>
  );
}

/** TREE 递归组装（parentCode 前端组树 + 同级 sortNo→code 排序；父链断裂按已知链挂载） */
function renderTreeLines(
  items: DictItem[],
  depth: number,
  parentCode: string,
  render: (item: DictItem, depth: number) => ReactNode,
): ReactNode[] {
  const children = items
    .filter((item) => item.parentCode === parentCode)
    .sort((a, b) => a.sortNo - b.sortNo || a.itemCode.localeCompare(b.itemCode));
  const nodes: ReactNode[] = [];
  for (const child of children) {
    nodes.push(render(child, depth));
    nodes.push(...renderTreeLines(items, depth + 1, child.itemCode, render));
  }
  return nodes;
}
