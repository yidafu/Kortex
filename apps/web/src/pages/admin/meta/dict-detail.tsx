import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Empty, Input, Panel, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import type { ReactNode } from "react";
import {
  errText,
  useDictItems,
  useDictTypeMutations,
  useDictItemMutations,
  useDictTypes,
} from "./api";
import type { DictItem, DictType } from "./api-types";
import { deepestLeaf, fullPathLabel } from "./dict-shared";
import { DictItemEditDialog } from "./dict-item-edit-dialog";
import { DictMoveDialog } from "./dict-move-dialog";

// 字典类型详情页（/admin/dicts/$dictKey——原 DictsPane 右侧项维护工作区整段迁移）：
// 头部（名称 + 键/结构/状态徽章 + 改名 inline + 启停 + 新增项）+ 项行树
// （TREE 递归 / FLAT 平铺 + ＋子项 / 编辑 / 子树移动 / 启停）+ 级联样例。
// 类型切换回列表页（本页无类型清单侧栏）；停用返回引用清单提示不阻断（F-M03-11-01）。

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
  crumbLink: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontSize: 12,
    padding: 0,
    ":hover": { color: "var(--kx-primary)" },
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
  headTags: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  desc: {
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
    margin: 0,
  },
  renameRow: { alignItems: "center", display: "flex", gap: 8, flex: 1 },
  renameInput: { maxWidth: 220 },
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

export function DictTypeDetailPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { dictKey } = useParams({ from: "/admin/dicts/$dictKey" });
  const [itemEditing, setItemEditing] = useState<ItemEditing>(null);
  const [moving, setMoving] = useState<DictItem | null>(null);
  const [renaming, setRenaming] = useState(false);
  const [renameText, setRenameText] = useState("");

  const typesQuery = useDictTypes();
  const all = typesQuery.data ?? [];
  const current: DictType | null = all.find((type) => type.dictKey === dictKey) ?? null;

  const itemsQuery = useDictItems(current?.dictKey ?? null);
  const items = itemsQuery.data ?? [];

  const { update: updateType, changeStatus: statusToggle } = useDictTypeMutations();
  const { update: updateItem } = useDictItemMutations();

  /** 类型启停（停用响应含引用清单提示不阻断） */
  async function toggleTypeStatus(type: DictType): Promise<void> {
    try {
      const result = await statusToggle.mutateAsync({
        dictKey: type.dictKey,
        body: {
          status: type.status === "ENABLED" ? "DISABLED" : "ENABLED",
          version: type.versionNo,
        },
      });
      if (result.dictType.status === "DISABLED" && result.references.length > 0) {
        toast(t("adminMeta.dicts.disableWithRefs", { count: result.references.length }), "info");
      } else {
        toast(
          result.dictType.status === "ENABLED"
            ? t("adminMeta.dicts.enabled")
            : t("adminMeta.dicts.disabled"),
          "success",
        );
      }
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  async function renameType(): Promise<void> {
    if (current === null) return;
    try {
      await updateType.mutateAsync({
        dictKey: current.dictKey,
        body: { name: renameText.trim(), version: current.versionNo },
      });
      toast(t("adminMeta.dicts.renamed"), "success");
      setRenaming(false);
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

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
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / </span>
        <button
          type="button"
          {...stylex.props(styles.crumbLink)}
          onClick={() => void navigate({ to: "/admin/dicts" })}
        >
          {t("nav.admin.dicts")}
        </button>
        <span {...stylex.props(styles.crumb)}> / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{current?.name ?? dictKey}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        {typesQuery.isPending ? (
          <Panel>
            <span {...stylex.props(styles.empty)}>{t("adminMeta.common.loading")}</span>
          </Panel>
        ) : current === null ? (
          <Panel>
            <Empty
              text={t("adminMeta.dicts.notFound")}
              action={
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => void navigate({ to: "/admin/dicts" })}
                >
                  {t("nav.admin.dicts")}
                </Button>
              }
            />
          </Panel>
        ) : (
          <>
            <Panel
              title={current.name}
              hint={
                <span {...stylex.props(styles.headTags)}>
                  <Tag tone="muted">{current.dictKey}</Tag>
                  <Tag tone={current.structure === "TREE" ? "violet" : "primary"}>
                    {t(
                      current.structure === "TREE"
                        ? "adminMeta.dicts.structureTree"
                        : "adminMeta.dicts.structureFlat",
                    )}
                  </Tag>
                  <Tag tone={current.status === "ENABLED" ? "success" : "muted"} dot>
                    {t(
                      current.status === "ENABLED"
                        ? "adminMeta.common.enabled"
                        : "adminMeta.common.disabled",
                    )}
                  </Tag>
                </span>
              }
              actions={
                renaming ? (
                  <span {...stylex.props(styles.renameRow)}>
                    <Input
                      value={renameText}
                      onChange={setRenameText}
                      size="sm"
                      ariaLabel={t("adminMeta.common.newName")}
                    />
                    <Button size="sm" variant="primary" onClick={() => void renameType()}>
                      {t("adminMeta.common.save")}
                    </Button>
                    <Button
                      size="sm"
                      variant="secondary"
                      onClick={() => {
                        setRenaming(false);
                      }}
                    >
                      {t("adminMeta.common.cancel")}
                    </Button>
                  </span>
                ) : (
                  <>
                    <Button
                      size="sm"
                      variant="secondary"
                      onClick={() => {
                        setRenameText(current.name);
                        setRenaming(true);
                      }}
                    >
                      {t("adminMeta.common.rename")}
                    </Button>
                    <Button
                      size="sm"
                      variant="secondary"
                      onClick={() => void toggleTypeStatus(current)}
                    >
                      {t(
                        current.status === "ENABLED"
                          ? "adminMeta.common.disable"
                          : "adminMeta.common.enable",
                      )}
                    </Button>
                    <Button
                      size="sm"
                      variant="primary"
                      onClick={() => setItemEditing({ editing: null, parentCode: "" })}
                    >
                      {t("adminMeta.dicts.addItem")}
                    </Button>
                  </>
                )
              }
            >
              {current.description !== null && current.description !== undefined && (
                <p {...stylex.props(styles.desc)}>{current.description}</p>
              )}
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
            </Panel>
            {itemEditing !== null && (
              <DictItemEditDialog
                dictType={current}
                items={items}
                editing={itemEditing.editing}
                defaultParentCode={itemEditing.parentCode}
                onClose={() => setItemEditing(null)}
              />
            )}
            {moving !== null && (
              <DictMoveDialog
                dictType={current}
                items={items}
                item={moving}
                onClose={() => setMoving(null)}
              />
            )}
          </>
        )}
      </div>
    </div>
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
