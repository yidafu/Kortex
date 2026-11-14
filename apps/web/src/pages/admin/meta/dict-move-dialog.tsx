import { Button, Dialog, FieldHint, Select, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import { errText, useDictItemMutations } from "./api";
import type { DictItem, DictType } from "./api-types";
import { fullPathLabel, subtreeCodes } from "./dict-shared";

// 字典项子树移动弹框：防环（目标 ∈ 被移动子树则禁选——subtreeCodes 与后端同构）+
// 层级上限后端兜底 42232/42233。由父组件条件挂载。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
});

export function DictMoveDialog(props: {
  dictType: DictType;
  items: DictItem[];
  item: DictItem;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const move = useDictItemMutations().move;
  // 父组件条件挂载：每次打开全新挂载、modal 期间 item 不可变——初始值取打开时现态
  const [parentCode, setParentCode] = useState(props.item.parentCode);
  const [error, setError] = useState("");

  /** 防环禁选 = 被移动子树集合（含自身）；候选再限启用项 */
  const options = useMemo(() => {
    const blocked = subtreeCodes(props.items, props.item.itemCode);
    return props.items
      .filter(
        (candidate) =>
          candidate.status === "ENABLED" &&
          candidate.itemCode !== props.item.itemCode &&
          !blocked.has(candidate.itemCode),
      )
      .map((candidate) => ({
        value: candidate.itemCode,
        label: fullPathLabel(props.items, candidate.itemCode),
      }));
  }, [props.items, props.item]);

  async function submit(): Promise<void> {
    setError("");
    if (parentCode === props.item.parentCode) {
      setError(t("adminMeta.dicts.parentUnchanged"));
      return;
    }
    try {
      await move.mutateAsync({
        dictKey: props.dictType.dictKey,
        itemCode: props.item.itemCode,
        body: { parentCode, version: props.item.versionNo },
      });
      toast(t("adminMeta.dicts.subtreeMoved"), "success");
      props.onClose();
    } catch (e) {
      setError(errText(e));
    }
  }

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t("adminMeta.dicts.subtreeMove", { name: props.item.label })}
      hint={t("adminMeta.dicts.moveExplain")}
      width={480}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("adminMeta.common.cancel")}
          </Button>
          <Button variant="primary" disabled={move.isPending} onClick={() => void submit()}>
            {t("adminMeta.dicts.move")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.dicts.newParent")}</span>
        <Select
          value={parentCode}
          onChange={setParentCode}
          options={options}
          placeholder={t("adminMeta.dicts.moveToRoot")}
          ariaLabel={t("adminMeta.dicts.newParent")}
        />
        <FieldHint>{t("adminMeta.dicts.moveRootHint")}</FieldHint>
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
