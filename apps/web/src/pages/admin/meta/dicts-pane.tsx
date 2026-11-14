import { Button, Input, Panel, Split, Tag, toast } from "@kortex/ui";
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
import { DictTypeCreateDialog } from "./dict-type-create-dialog";

// 字典管理页签（原仓设计稿 20 形态迁移，K2 组件基线重建）：Split 主从——
// 左类型清单 + 右项维护工作区（FLAT 平铺 / TREE 级联树 + 子树移动）；
// 类型改名/启停在右工作区头部；停用返回引用清单提示不阻断（F-M03-11-01）。

/** 类型清单取数上限（触顶 = 左清单可能截断，须显式警示——原仓 FE-DESIGN-06 纪律） */
const DICT_TYPE_SCAN_SIZE = 200;

const styles = stylex.create({
  pane: { display: "flex", flexDirection: "column", flex: 1, minHeight: 0 },
  listWrap: { display: "flex", flexDirection: "column", gap: 2, minHeight: 0 },
  typeRow: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 8,
    justifyContent: "space-between",
    padding: "6px 8px",
    textAlign: "left",
    width: "100%",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  typeRowActive: { backgroundColor: "var(--kx-primary-soft)" },
  typeRowMain: {
    display: "flex",
    flexDirection: "column",
    gap: 2,
    minWidth: 0,
  },
  typeName: { fontWeight: 500, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "pre" },
  typeKey: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11.5,
  },
  warn: {
    color: "var(--kx-warning)",
    fontSize: 12,
    lineHeight: 1.5,
    marginTop: 8,
  },
  note: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.5,
    marginTop: 8,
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
    fontSize: 11.5,
  },
  lineDisabled: { opacity: 0.55 },
  disabledSuffix: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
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

export function DictsPane() {
  const { t } = useTranslation();
  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [createTypeOpen, setCreateTypeOpen] = useState(false);
  const [itemEditing, setItemEditing] = useState<ItemEditing>(null);
  const [moving, setMoving] = useState<DictItem | null>(null);
  const [renaming, setRenaming] = useState(false);
  const [renameText, setRenameText] = useState("");

  const typesQuery = useDictTypes();
  const all = typesQuery.data ?? [];
  const current: DictType | null =
    all.find((type) => type.dictKey === selectedKey) ?? all[0] ?? null;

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

  return (
    <div {...stylex.props(styles.pane)}>
      <Split
        asideWidth={300}
        asideSide="left"
        aside={<TypeListAside />}
        main={
          current !== null ? (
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
          ) : (
            <Panel>
              <span {...stylex.props(styles.empty)}>{t("adminMeta.dicts.emptyHint")}</span>
            </Panel>
          )
        }
      />

      {createTypeOpen && <DictTypeCreateDialog onClose={() => setCreateTypeOpen(false)} />}
      {itemEditing !== null && current !== null && (
        <DictItemEditDialog
          dictType={current}
          items={items}
          editing={itemEditing.editing}
          defaultParentCode={itemEditing.parentCode}
          onClose={() => setItemEditing(null)}
        />
      )}
      {moving !== null && current !== null && (
        <DictMoveDialog
          dictType={current}
          items={items}
          item={moving}
          onClose={() => setMoving(null)}
        />
      )}
    </div>
  );

  /** 左栏：类型清单 + 触顶警示 + 键/结构不可改规则说明 */
  function TypeListAside(): ReactNode {
    return (
      <Panel
        title={t("adminMeta.dicts.dictTypes")}
        hint={t("adminMeta.dicts.keyImmutable")}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateTypeOpen(true)}>
            {t("adminMeta.dicts.createDict")}
          </Button>
        }
      >
        {typesQuery.isLoading ? (
          <span {...stylex.props(styles.empty)}>{t("adminMeta.common.loading")}</span>
        ) : (
          <div {...stylex.props(styles.listWrap)}>
            {all.map((type) => (
              <button
                key={type.dictKey}
                type="button"
                {...stylex.props(
                  styles.typeRow,
                  current?.dictKey === type.dictKey && styles.typeRowActive,
                )}
                onClick={() => setSelectedKey(type.dictKey)}
              >
                <span {...stylex.props(styles.typeRowMain)}>
                  <span {...stylex.props(styles.typeName)}>{type.name}</span>
                  <span {...stylex.props(styles.typeKey)}>{type.dictKey}</span>
                </span>
                <span {...stylex.props(styles.headTags)}>
                  <Tag tone={type.structure === "TREE" ? "violet" : "primary"}>
                    {t(
                      type.structure === "TREE"
                        ? "adminMeta.dicts.structureTree"
                        : "adminMeta.dicts.structureFlat",
                    )}
                  </Tag>
                  <Tag tone={type.status === "ENABLED" ? "success" : "muted"} dot>
                    {t(
                      type.status === "ENABLED"
                        ? "adminMeta.common.enabled"
                        : "adminMeta.common.disabled",
                    )}
                  </Tag>
                </span>
              </button>
            ))}
            {all.length === 0 && (
              <span {...stylex.props(styles.empty)}>{t("adminMeta.dicts.noTypes")}</span>
            )}
          </div>
        )}
        {all.length >= DICT_TYPE_SCAN_SIZE && (
          <div {...stylex.props(styles.warn)}>
            {t("adminMeta.dicts.listTruncated", { limit: DICT_TYPE_SCAN_SIZE })}
          </div>
        )}
        <div {...stylex.props(styles.note)}>{t("adminMeta.dicts.ruleNote")}</div>
      </Panel>
    );
  }

  /** 单行渲染（FLAT 平铺 / TREE 递归共用；TREE 行含 ＋子项 / 移动 操作） */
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
